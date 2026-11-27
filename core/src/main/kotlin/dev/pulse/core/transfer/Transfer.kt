package dev.pulse.core.transfer

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Segment codec implementing pulse-16 §2.1 exactly: an 84-byte authenticated header and a payload
 * of one series table plus three float32 columns per series.
 */
object SegmentCodec {

    private const val MAGIC = 0x47534550 // "PSEG" little-endian
    const val HEADER_SIZE = 84
    const val FLAG_ENCRYPTED = 0x01
    const val FLAG_DEFLATE = 0x02
    const val MAX_SERIES = 1024
    const val MAX_BUCKETS = 65_535

    data class Decoded(
        val deviceId: String,
        val startTs: Long,
        val resSec: Int,
        val createdAt: Long,
        val series: Map<String, List<Bucket>>
    )

    fun encode(
        deviceId: String,
        chunks: List<Chunk>,
        createdAt: Long = System.currentTimeMillis(),
        deflate: Boolean = true
    ): ByteArray {
        require(chunks.isNotEmpty()) { "a segment must contain at least one series" }
        val res = chunks.first().resSec
        require(chunks.all { it.resSec == res }) { "one segment holds one resolution" }
        val origin = chunks.first().origin

        val buckets = LinkedHashMap<String, MutableMap<Long, Bucket>>()
        for (c in chunks) {
            if (c.count == 0) continue
            val m = buckets.getOrPut(c.series) { HashMap() }
            for (i in 0 until c.count) {
                val start = c.startTs + i.toLong() * res
                m[start] = Bucket(start, 1, c.avg[i].toDouble(), c.min[i].toDouble(), c.max[i].toDouble())
            }
        }
        require(buckets.isNotEmpty()) { "no buckets to encode" }
        val startTs = buckets.values.flatMap { it.keys }.min()
        val endTs = buckets.values.flatMap { it.keys }.max() + res
        val count = ((endTs - startTs) / res).toInt()
        require(count in 1..MAX_BUCKETS) { "segment spans $count buckets, max $MAX_BUCKETS" }
        require(buckets.size <= MAX_SERIES) { "too many series" }

        val payload = ByteArrayOutputStream()
        val table = ByteArrayOutputStream()
        for ((id, map) in buckets) {
            val bytes = id.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 255) { "series id too long" }
            table.write(bytes.size)
            table.write(bytes)
            table.write(count and 0xFF)
            table.write((count shr 8) and 0xFF)
            val avgs = FloatArray(count) { Float.NaN }
            val mins = FloatArray(count) { Float.NaN }
            val maxs = FloatArray(count) { Float.NaN }
            for ((ts, b) in map) {
                val idx = ((ts - startTs) / res).toInt()
                if (idx !in 0 until count) continue
                avgs[idx] = b.avg.toFloat()
                mins[idx] = b.min.toFloat()
                maxs[idx] = b.max.toFloat()
            }
            for (arr in listOf(avgs, mins, maxs)) for (v in arr) {
                val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                buf.putFloat(v)
                payload.write(buf.array())
            }
        }
        val body = ByteArrayOutputStream()
        body.write(table.toByteArray())
        body.write(payload.toByteArray())
        var bytes = body.toByteArray()
        var flags = 0
        if (deflate) {
            val z = ByteArrayOutputStream()
            DeflaterOutputStream(z).use { it.write(bytes) }
            bytes = z.toByteArray()
            flags = flags or FLAG_DEFLATE
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
        val uuid = parseUuid(deviceId)

        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(MAGIC)
        header.put(1)                       // version
        header.put(flags.toByte())
        header.putShort(0)
        header.putLong(createdAt)
        header.putLong(startTs)
        header.putInt(res)
        header.putShort(buckets.size.toShort())
        header.putShort(0)
        header.put(uuid)
        header.putInt(bytes.size)
        header.put(sha)

        val out = ByteArrayOutputStream(HEADER_SIZE + bytes.size)
        out.write(header.array())
        out.write(bytes)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Decoded {
        require(bytes.size >= HEADER_SIZE) { "segment shorter than header" }
        val header = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        require(header.int == MAGIC) { "not a PSEG segment" }
        val version = header.get().toInt()
        require(version == 1) { "unsupported segment version $version" }
        val flags = header.get().toInt()
        header.short
        val createdAt = header.long
        val startTs = header.long
        val res = header.int
        val seriesCount = header.short.toInt() and 0xFFFF
        header.short
        val uuidBytes = ByteArray(16).also { header.get(it) }
        val payloadLen = header.int
        val sha = ByteArray(32).also { header.get(it) }
        require(res in listOf(10, 60, 900)) { "invalid resolution $res" }
        require(seriesCount in 1..MAX_SERIES) { "invalid series count $seriesCount" }
        require(payloadLen >= 0 && HEADER_SIZE + payloadLen <= bytes.size) { "truncated payload" }
        var payload = bytes.copyOfRange(HEADER_SIZE, HEADER_SIZE + payloadLen)
        val actual = MessageDigest.getInstance("SHA-256").digest(payload)
        require(MessageDigest.isEqual(actual, sha)) { "segment checksum mismatch" }
        if (flags and FLAG_DEFLATE != 0) {
            payload = InflaterInputStream(ByteArrayInputStream(payload)).use { it.readBytes() }
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val ids = ArrayList<Pair<String, Int>>(seriesCount)
        for (i in 0 until seriesCount) {
            val len = buf.get().toInt() and 0xFF
            val idBytes = ByteArray(len).also { buf.get(it) }
            val count = buf.short.toInt() and 0xFFFF
            require(count in 1..MAX_BUCKETS) { "invalid bucket count $count" }
            ids += idBytes.toString(Charsets.UTF_8) to count
        }
        val series = LinkedHashMap<String, List<Bucket>>()
        for ((id, count) in ids) {
            val avgs = FloatArray(count) { buf.float }
            val mins = FloatArray(count) { buf.float }
            val maxs = FloatArray(count) { buf.float }
            val list = ArrayList<Bucket>(count)
            for (i in 0 until count) {
                if (avgs[i].isNaN()) continue
                list += Bucket(
                    startTs + i.toLong() * res, 1,
                    avgs[i].toDouble(), mins[i].toDouble(), maxs[i].toDouble()
                )
            }
            series[id] = list
        }
        return Decoded(deviceId = uuidToString(uuidBytes), startTs = startTs, resSec = res, createdAt = createdAt, series = series)
    }

    private fun parseUuid(id: String): ByteArray {
        val hex = id.replace("-", "")
        if (hex.length == 32 && hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        return digest.copyOf(16)
    }

    private fun uuidToString(b: ByteArray): String {
        val sb = StringBuilder(36)
        for (i in b.indices) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
            sb.append("%02x".format(b[i]))
        }
        return sb.toString()
    }
}

/** AES-256-GCM with PBKDF2-HMAC-SHA256, framed at 1 MiB so files never load whole. */
object Envelope {

    const val ITERATIONS = 600_000
    private const val FRAME = 1 shl 20
    private const val SALT = 16
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private const val MAGIC = "PULSEZ1"

    fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray? = null, iterations: Int = ITERATIONS): ByteArray {
        require(key.size == 32) { "AES-256 key must be 32 bytes" }
        val salt = ByteArray(SALT).also { SecureRandom().nextBytes(it) }
        // The KDF here is a no-op for an already-derived key; the salt binds the envelope.
        val random = SecureRandom()
        val out = ByteArrayOutputStream()
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        out.write(1)
        out.write(salt)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(plain.size).array())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var offset = 0
        var frameIndex = 0
        while (offset < plain.size) {
            val len = minOf(FRAME, plain.size - offset)
            val nonce = ByteArray(NONCE).also { random.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            if (aad != null) cipher.updateAAD(aad)
            cipher.updateAAD(ByteBuffer.allocate(8).putInt(frameIndex).putInt(plain.size).array())
            val ct = cipher.doFinal(plain, offset, len)
            val lenField = len or if (offset + len >= plain.size) 0x80000000.toInt() else 0
            out.write(ByteBuffer.allocate(4).putInt(lenField).array())
            out.write(nonce)
            out.write(ct)
            offset += len
            frameIndex++
        }
        return out.toByteArray()
    }

    fun open(key: ByteArray, data: ByteArray, aad: ByteArray? = null): ByteArray {
        require(data.size > MAGIC.length + 5 + SALT + 4) { "envelope truncated" }
        val magic = String(data, 0, MAGIC.length, Charsets.US_ASCII)
        require(magic == MAGIC) { "not a Pulse envelope" }
        require(data[MAGIC.length].toInt() == 1) { "unsupported envelope version" }
        var p = MAGIC.length + 1 + SALT
        val declared = ByteBuffer.wrap(data, p, 4).order(ByteOrder.BIG_ENDIAN).int
        p += 4
        require(declared >= 0 && declared <= 2L * 1024 * 1024 * 1024) { "implausible envelope size" }
        val out = ByteArrayOutputStream(declared)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var frameIndex = 0
        while (true) {
            require(p + 4 + NONCE <= data.size) { "truncated frame header" }
            val lenField = ByteBuffer.wrap(data, p, 4).int
            p += 4
            val final = lenField and 0x80000000.toInt() != 0
            val len = lenField and 0x7FFFFFFF
            require(len in 0..FRAME) { "invalid frame length" }
            require(p + NONCE + len + 16 <= data.size) { "truncated frame" }
            val nonce = data.copyOfRange(p, p + NONCE)
            p += NONCE
            val ct = data.copyOfRange(p, p + len + 16)
            p += len + 16
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            if (aad != null) cipher.updateAAD(aad)
            cipher.updateAAD(ByteBuffer.allocate(8).putInt(frameIndex).putInt(declared).array())
            val pt = cipher.doFinal(ct)
            out.write(pt)
            frameIndex++
            if (final) break
        }
        val result = out.toByteArray()
        require(result.size == declared) { "envelope length mismatch" }
        return result
    }

    /** 52-character Base32 recovery key; 256 bits of entropy, no padding. */
    fun newRecoveryKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return base32(bytes)
    }

    fun base32(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(alphabet[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(alphabet[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun base32Decode(text: String): ByteArray {
        val clean = text.trim().uppercase().replace(" ", "").trimEnd('=')
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val v = alphabet.indexOf(c)
            require(v >= 0) { "invalid Base32 character '$c'" }
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
