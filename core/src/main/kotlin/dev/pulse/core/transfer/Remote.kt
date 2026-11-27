package dev.pulse.core.transfer

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class RemoteObject(val name: String, val bytes: Long)

/** Option C talks to storage the user already owns; Pulse never runs a server. */
interface RemoteStore {
    val description: String
    fun list(prefix: String): List<RemoteObject>
    fun put(name: String, bytes: ByteArray): Boolean
    fun get(name: String): ByteArray?
}

/** Option B/C on a mounted volume or synced folder. */
class FolderRemote(private val root: Path) : RemoteStore {
    override val description: String get() = "Folder ${root.toAbsolutePath()}"

    override fun list(prefix: String): List<RemoteObject> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { root.relativize(it).toString().replace('\\', '/') }
                .filter { it.startsWith(prefix) }
                .map { RemoteObject(it, Files.size(root.resolve(it))) }
                .toList()
        }
    }

    override fun put(name: String, bytes: ByteArray): Boolean {
        val target = root.resolve(name).normalize()
        require(target.startsWith(root.normalize())) { "path escapes remote root" }
        Files.createDirectories(target.parent)
        val tmp = target.resolveSibling(target.fileName.toString() + ".part")
        Files.write(tmp, bytes)
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        return true
    }

    override fun get(name: String): ByteArray? {
        val target = root.resolve(name).normalize()
        if (!target.startsWith(root.normalize()) || !Files.isRegularFile(target)) return null
        return Files.readAllBytes(target)
    }
}

/** WebDAV (Nextcloud, ownCloud, Synology, mailbox.de, ...). Basic auth over TLS. */
class WebDavRemote(
    baseUrl: String,
    private val username: String,
    private val password: String
) : RemoteStore {
    private val base = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    override val description: String get() = "WebDAV $base"

    private fun auth(): String =
        "Basic " + java.util.Base64.getEncoder().encodeToString("$username:$password".toByteArray())

    override fun list(prefix: String): List<RemoteObject> {
        val dir = base + prefix.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"""
        val req = HttpRequest.newBuilder(URI.create(dir))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", auth())
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .method("PROPFIND", HttpRequest.BodyPublishers.ofString(body))
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299 && resp.statusCode() != 207) {
            throw IllegalStateException("WebDAV PROPFIND returned ${resp.statusCode()}")
        }
        val out = ArrayList<RemoteObject>()
        val regex = Regex("<[^:>]*:?href>([^<]+)</[^:>]*:?href>|<[^:>]*:?getcontentlength>([^<]+)</", RegexOption.IGNORE_CASE)
        val hrefs = Regex("<[^>]*href>([^<]+)</[^>]*href>", RegexOption.IGNORE_CASE).findAll(resp.body())
            .map { it.groupValues[1] }
            .toList()
        val lengths = Regex("<[^>]*getcontentlength>([^<]+)</[^>]*getcontentlength>", RegexOption.IGNORE_CASE)
            .findAll(resp.body()).map { it.groupValues[1].toLongOrNull() ?: 0L }.toList()
        hrefs.forEachIndexed { i, href ->
            val decoded = java.net.URLDecoder.decode(href, Charsets.UTF_8)
            if (decoded.endsWith("/")) return@forEachIndexed
            val rel = decoded.substringAfter(basePath(), "").removePrefix("/")
            if (rel.isEmpty() || !rel.startsWith(prefix)) return@forEachIndexed
            out += RemoteObject(rel, lengths.getOrElse(i) { 0L })
        }
        return out
    }

    private fun basePath(): String = runCatching { URI.create(base).path }.getOrDefault("/")
        .let { if (it.endsWith("/")) it else "$it/" }

    override fun put(name: String, bytes: ByteArray): Boolean {
        val req = HttpRequest.newBuilder(URI.create(base + name))
            .timeout(Duration.ofMinutes(5))
            .header("Authorization", auth())
            .header("Content-Type", "application/octet-stream")
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.discarding())
        return resp.statusCode() in 200..299
    }

    override fun get(name: String): ByteArray? {
        val req = HttpRequest.newBuilder(URI.create(base + name))
            .timeout(Duration.ofMinutes(5))
            .header("Authorization", auth())
            .GET().build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray())
        return if (resp.statusCode() in 200..299) resp.body() else null
    }
}

/**
 * S3-compatible object storage with SigV4 signing (AWS, MinIO, Backblaze B2 S3, Cloudflare R2).
 * Path-style addressing: `<endpoint>/<bucket>/<key>`.
 */
class S3Remote(
    private val endpoint: String,
    private val region: String,
    private val bucket: String,
    private val accessKey: String,
    private val secretKey: String,
    private val prefix: String = "pulse"
) : RemoteStore {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .version(HttpClient.Version.HTTP_1_1)
        .build()

    override val description: String get() = "S3 $endpoint/$bucket/$prefix"

    override fun list(prefix: String): List<RemoteObject> {
        val keyPrefix = listOf(prefix.trim('/'), "").filter { it.isNotEmpty() }.joinToString("/")
        val query = "list-type=2&max-keys=500&prefix=${encode(keyPrefix)}"
        val resp = send("GET", keyPrefix, query, ByteArray(0))
        if (resp.statusCode() !in 200..299) throw IllegalStateException("S3 LIST returned ${resp.statusCode()}: ${resp.body().take(200)}")
        val body = String(resp.body(), Charsets.UTF_8)
        val keys = Regex("<Key>([^<]+)</Key>").findAll(body).map { unescapeXml(it.groupValues[1]) }.toList()
        val sizes = Regex("<Size>(\\d+)</Size>").findAll(body).map { it.groupValues[1].toLong() }.toList()
        return keys.mapIndexed { i, k -> RemoteObject(k, sizes.getOrElse(i) { 0L }) }
    }

    override fun put(name: String, bytes: ByteArray): Boolean {
        val resp = send("PUT", name, "", bytes)
        if (resp.statusCode() !in 200..299) throw IllegalStateException("S3 PUT returned ${resp.statusCode()}: ${String(resp.body()).take(200)}")
        return true
    }

    override fun get(name: String): ByteArray? {
        val resp = send("GET", name, "", ByteArray(0))
        return if (resp.statusCode() in 200..299) resp.body() else null
    }

    private fun send(method: String, key: String, query: String, body: ByteArray): HttpResponse<ByteArray> {
        val uri = URI.create("${endpoint.trimEnd('/')}/$bucket/${encodePath(key)}" + if (query.isEmpty()) "" else "?$query")
        val host = uri.host + if (uri.port > 0 && uri.port != 443 && uri.port != 80) ":${uri.port}" else ""
        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val amzDate = now.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
        val dateStamp = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val payloadHash = hex(MessageDigest.getInstance("SHA-256").digest(body))
        val canonicalQuery = if (query.isEmpty()) "" else query.split('&').sorted().joinToString("&")
        val canonicalHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\n"
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"
        val canonicalRequest = listOf(
            method,
            uri.path.ifEmpty { "/" },
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash
        ).joinToString("\n")
        val scope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(MessageDigest.getInstance("SHA-256").digest(canonicalRequest.toByteArray()))}"
        val kDate = hmac(("AWS4" + secretKey).toByteArray(), dateStamp)
        val kRegion = hmac(kDate, region)
        val kService = hmac(kRegion, "s3")
        val kSigning = hmac(kService, "aws4_request")
        val signature = hex(hmac(kSigning, stringToSign))
        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signedHeaders, Signature=$signature"

        val builder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofMinutes(5))
            .header("x-amz-date", amzDate)
            .header("x-amz-content-sha256", payloadHash)
            .header("Authorization", authorization)
        if (method == "PUT") builder.header("Content-Type", "application/octet-stream")
        val publisher = if (body.isEmpty()) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body)
        return client.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    companion object {
        private fun hmac(key: ByteArray, data: String): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data.toByteArray())
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        private fun encode(s: String): String =
            URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

        private fun encodePath(path: String): String = path.split('/').joinToString("/") { encode(it) }

        private fun unescapeXml(s: String): String = s
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
    }
}
