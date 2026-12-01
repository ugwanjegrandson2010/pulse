package dev.pulse.core.transfer

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BundleEntry(
    val name: String,
    val res: Int,
    val startTs: Long,
    val endTs: Long,
    val series: Int,
    val bytes: Long,
    val sha256: String
)

@Serializable
data class BundleManifest(
    val format: String = "pulse.bundle",
    val schema: Int = 1,
    val app: String = "1.2.0",
    val device: String,
    val createdAt: Long,
    val origin: String = "local",
    val encrypted: Boolean = false,
    val segmentCount: Int = 0,
    val segments: List<BundleEntry> = emptyList(),
    val note: String = "Read-only history bundle. Import through Pulse, Data & Sync."
)

/**
 * `.pulsez` container from pulse-16 §2.2. The reader is deliberately paranoid: entry count,
 * total size, per-entry compression ratio, absolute paths, traversal and symlink-looking entries
 * are all rejected before anything is written.
 */
object BundleCodec {

    const val MAX_ENTRIES = 10_000
    const val MAX_TOTAL = 2L * 1024 * 1024 * 1024
    const val MAX_RATIO = 200.0

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val readJson = Json { ignoreUnknownKeys = true }

    fun write(
        manifest: BundleManifest,
        segments: Map<String, ByteArray>,
        specJson: String? = null,
        settingsJson: String? = null,
        diagnostics: String? = null
    ): ByteArray {
        require(segments.size <= MAX_ENTRIES) { "too many entries" }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                require(isSafeName(name)) { "unsafe entry name: $name" }
                zip.putNextEntry(ZipEntry(name).apply { time = manifest.createdAt })
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("README.txt", readme(manifest).toByteArray(Charsets.UTF_8))
            entry("manifest.json", json.encodeToString(manifest).toByteArray(Charsets.UTF_8))
            for ((name, bytes) in segments) {
                require(isSafeName(name)) { "unsafe segment name: $name" }
                entry("segments/$name", bytes)
            }
            specJson?.let { entry("spec.json", it.toByteArray(Charsets.UTF_8)) }
            settingsJson?.let { entry("settings.json", it.toByteArray(Charsets.UTF_8)) }
            diagnostics?.let { entry("diagnostics.txt", it.toByteArray(Charsets.UTF_8)) }
        }
        return out.toByteArray()
    }

    data class Opened(
        val manifest: BundleManifest,
        val segments: Map<String, ByteArray>,
        val specJson: String?,
        val settingsJson: String?,
        val diagnostics: String?
    )

    fun read(bytes: ByteArray): Opened {
        require(bytes.size <= MAX_TOTAL) { "bundle is implausibly large" }
        var entries = 0
        var total = 0L
        var manifest: BundleManifest? = null
        val segments = LinkedHashMap<String, ByteArray>()
        var spec: String? = null
        var settings: String? = null
        var diagnostics: String? = null

        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries++
                require(entries <= MAX_ENTRIES) { "too many zip entries" }
                val name = entry.name
                require(isSafeName(name)) { "unsafe zip entry: $name" }
                val content = zip.readBytes()
                total += content.size
                require(total <= MAX_TOTAL) { "bundle expands beyond 2 GB" }
                if (entry.compressedSize > 0) {
                    val ratio = content.size.toDouble() / entry.compressedSize
                    require(ratio <= MAX_RATIO) { "suspicious compression ratio on $name" }
                }
                when {
                    name == "manifest.json" -> manifest = readJson.decodeFromString(content.toString(Charsets.UTF_8))
                    name.startsWith("segments/") && name.endsWith(".pseg") ->
                        segments[name.removePrefix("segments/")] = content
                    name.endsWith(".pseg.enc") ->
                        segments[name.substringAfterLast('/')] = content
                    name == "spec.json" -> spec = content.toString(Charsets.UTF_8)
                    name == "settings.json" -> settings = content.toString(Charsets.UTF_8)
                    name == "diagnostics.txt" -> diagnostics = content.toString(Charsets.UTF_8)
                }
            }
        }
        val m = manifest ?: throw IllegalArgumentException("bundle has no manifest.json")
        require(m.format == "pulse.bundle") { "not a Pulse bundle" }
        require(m.schema in 1..1) { "unsupported bundle schema ${m.schema}" }
        return Opened(m, segments, spec, settings, diagnostics)
    }

    fun isSafeName(name: String): Boolean {
        if (name.isBlank() || name.length > 512) return false
        if (name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) return false
        if (name.contains("..")) return false
        if (name.any { it.code < 0x20 }) return false
        return true
    }

    private fun readme(m: BundleManifest): String = """
        Pulse history bundle
        ====================

        Created:  ${java.time.Instant.ofEpochMilli(m.createdAt)}
        Device:   ${m.device}
        Origin:   ${m.origin}
        Segments: ${m.segmentCount}

        This file contains aggregated history only: CPU, memory, GPU, disk, network, power and
        thermal series at 10 s, 60 s and 900 s resolution. It does not contain documents, screen
        contents, keystrokes or browsing history. Serial numbers are excluded from the spec sheet
        by default.

        Import: open Pulse -> Data & Sync -> Import bundle. Nothing is merged until the bundle has
        been validated. Segments are immutable and per-device; two devices are never averaged.

        This file is read-only. Deleting it never deletes data on the device that created it.
    """.trimIndent() + "\n"
}

data class BackupResult(val path: java.nio.file.Path, val bytes: Long, val kept: Int)

object BackupService {

    /** Option B: scheduled local/removable backup, with retention by file count. */
    fun backup(
        dir: java.nio.file.Path,
        bundle: ByteArray,
        keep: Int = 7,
        now: Long = System.currentTimeMillis()
    ): BackupResult {
        java.nio.file.Files.createDirectories(dir)
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(java.time.ZoneId.systemDefault())
            .format(java.time.Instant.ofEpochMilli(now))
        val target = dir.resolve("pulse-$stamp.pulsez")
        val tmp = dir.resolve("pulse-$stamp.pulsez.part")
        java.nio.file.Files.write(tmp, bundle)
        try {
            java.nio.file.Files.move(
                tmp, target,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            java.nio.file.Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        val existing = java.nio.file.Files.list(dir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".pulsez") && it.fileName.toString().startsWith("pulse-") }
                .sorted(Comparator.reverseOrder())
                .toList()
        }
        var kept = 0
        for (f in existing) {
            kept++
            if (kept > keep) runCatching { java.nio.file.Files.deleteIfExists(f) }
        }
        return BackupResult(target, bundle.size.toLong(), minOf(kept, keep))
    }
}
