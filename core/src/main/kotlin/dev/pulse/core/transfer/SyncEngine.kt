package dev.pulse.core.transfer

import dev.pulse.core.metrics.Chunk
import dev.pulse.core.store.SqliteStore
import kotlin.math.floor

data class SyncReport(
    val pushed: Int = 0,
    val pulled: Int = 0,
    val segments: Int = 0,
    val buckets: Long = 0,
    val skipped: Int = 0,
    val errors: List<String> = emptyList()
) {
    fun summary(): String = buildString {
        append("$pushed pushed, $pulled pulled")
        if (segments > 0) append(", $segments segments imported")
        if (skipped > 0) append(", $skipped already present")
        if (errors.isNotEmpty()) append(", ${errors.size} errors")
    }
}

/**
 * One format, three transports (pulse-16). Export writes immutable, content-addressed segments;
 * import validates before writing anything and merges by primary key, keeping the copy with the
 * most samples. Devices are never averaged: each segment carries its own origin UUID.
 */
class SyncEngine(
    private val store: SqliteStore,
    private val deviceId: String,
    private val key: ByteArray? = null
) {
    private val prefix = "pulse"

    fun buildSegments(fromSec: Long, toSec: Long, includeTenSecond: Boolean = false): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val resolutions = buildList {
            add(900); add(60)
            if (includeTenSecond) add(10)
        }
        for (res in resolutions) {
            val chunks = store.exportChunks(fromSec, toSec, res)
            if (chunks.isEmpty()) continue
            val encoded = SegmentCodec.encode(deviceId, chunks)
            val payload = if (key != null) Envelope.seal(key, encoded) else encoded
            val start = chunks.minOf { it.startTs }
            val suffix = if (key != null) ".pseg.enc" else ".pseg"
            val name = "$prefix/$deviceId/$res/$start-${sha256Hex(payload).take(12)}$suffix"
            out[name] = payload
        }
        return out
    }

    /** Option A: a complete, importable bundle. */
    fun exportBundle(fromSec: Long, toSec: Long, specJson: String? = null, settingsJson: String? = null, diagnostics: String? = null): ByteArray {
        val segments = buildSegments(fromSec, toSec, includeTenSecond = true)
        val manifest = BundleManifest(
            device = deviceId,
            createdAt = System.currentTimeMillis(),
            encrypted = key != null,
            segmentCount = segments.size,
            segments = segments.map { (name, bytes) ->
                BundleEntry(name, resOf(name), fromSec, toSec, 0, bytes.size.toLong(), sha256Hex(bytes).take(16))
            }
        )
        val zip = BundleCodec.write(manifest.copy(segments = emptyList()), segments, specJson, settingsJson, diagnostics)
        val k = key
        return if (k != null) Envelope.seal(k, zip) else zip
    }

    fun importBundle(bytes: ByteArray): SyncReport {
        val errors = ArrayList<String>()
        var zip = bytes
        if (String(bytes, 0, minOf(7, bytes.size), Charsets.US_ASCII) == "PULSEZ1") {
            val k = key ?: return SyncReport(errors = listOf("Bundle is encrypted: provide the recovery key first."))
            zip = runCatching { Envelope.open(k, bytes) }.getOrElse {
                return SyncReport(errors = listOf("Could not decrypt bundle: ${it.message}"))
            }
        }
        val opened = runCatching { BundleCodec.read(zip) }.getOrElse {
            return SyncReport(errors = listOf("Bundle rejected: ${it.message}"))
        }
        var imported = 0
        var buckets = 0L
        for ((name, data) in opened.segments) {
            val r = runCatching { importSegment(name, data) }.getOrElse {
                errors += "$name: ${it.message}"; null
            } ?: continue
            imported++
            buckets += r.buckets
        }
        return SyncReport(pulled = imported, segments = imported, buckets = buckets, errors = errors)
    }

    fun importSegment(name: String, bytes: ByteArray): SyncReport {
        val plain = if (String(bytes, 0, minOf(7, bytes.size), Charsets.US_ASCII) == "PULSEZ1") {
            key?.let { Envelope.open(it, bytes) } ?: throw IllegalArgumentException("segment is encrypted; no key configured")
        } else bytes
        val decoded = SegmentCodec.decode(plain)
        var chunks = 0
        var buckets = 0L
        for ((series, list) in decoded.series) {
            if (list.isEmpty()) continue
            val size = 256
            val grouped = list.groupBy { floor(it.startSec.toDouble() / (decoded.resSec * size)).toLong() * (decoded.resSec * size) }
            for ((start, group) in grouped) {
                val indexes = group.associate { ((it.startSec - start) / decoded.resSec).toInt() to it }
                val count = (indexes.keys.maxOrNull() ?: -1) + 1
                if (count <= 0 || count > 256) continue
                val avg = FloatArray(count) { Float.NaN }
                val min = FloatArray(count) { Float.NaN }
                val max = FloatArray(count) { Float.NaN }
                for ((idx, b) in indexes) {
                    if (idx !in 0 until count) continue
                    avg[idx] = b.avg.toFloat(); min[idx] = b.min.toFloat(); max[idx] = b.max.toFloat()
                }
                store.write(Chunk(decoded.deviceId, series, decoded.resSec, start, avg, min, max))
                chunks++
                buckets += count
            }
        }
        return SyncReport(segments = 1, buckets = buckets, pulled = 1)
    }

    /** Push everything in the window that the remote does not already have by name. */
    fun push(remote: RemoteStore, fromSec: Long, toSec: Long, includeTenSecond: Boolean = false): SyncReport {
        val errors = ArrayList<String>()
        val local = buildSegments(fromSec, toSec, includeTenSecond)
        val existing = runCatching { remote.list(prefix) }.getOrElse {
            return SyncReport(errors = listOf("Cannot list remote: ${it.message}"))
        }.map { it.name }.toHashSet()
        var pushed = 0
        var skipped = 0
        for ((name, bytes) in local) {
            if (name in existing) { skipped++; continue }
            val ok = runCatching { remote.put(name, bytes) }.getOrElse { errors += "$name: ${it.message}"; false }
            if (ok) pushed++ else errors += "$name: upload rejected"
        }
        return SyncReport(pushed = pushed, skipped = skipped, segments = local.size, errors = errors)
    }

    /** Pull segments this device has not imported yet. Origin namespaces are preserved. */
    fun pull(remote: RemoteStore, maxFiles: Int = 40): SyncReport {
        val errors = ArrayList<String>()
        val remoteFiles = runCatching { remote.list("$prefix/") }.getOrElse {
            return SyncReport(errors = listOf("Cannot list remote: ${it.message}"))
        }
        val ownPrefix = "$prefix/$deviceId/"
        var pulled = 0
        var buckets = 0L
        var skipped = 0
        for (obj in remoteFiles) {
            if (obj.name.startsWith(ownPrefix)) continue
            if (!obj.name.endsWith(".pseg") && !obj.name.endsWith(".pseg.enc")) continue
            if (pulled >= maxFiles) break
            if (isAlreadyImported(obj.name, obj.bytes)) { skipped++; continue }
            val data = runCatching { remote.get(obj.name) }.getOrNull() ?: run { errors += "${obj.name}: download failed"; null } ?: continue
            val r = runCatching { importSegment(obj.name, data) }.getOrElse { errors += "${obj.name}: ${it.message}"; null } ?: continue
            markImported(obj.name, obj.bytes)
            pulled++
            buckets += r.buckets
        }
        return SyncReport(pulled = pulled, skipped = skipped, buckets = buckets, errors = errors)
    }

    fun sync(remote: RemoteStore, days: Int = 7): SyncReport {
        val now = System.currentTimeMillis() / 1000
        val from = now - days.toLong() * 86_400
        val a = push(remote, from, now)
        val b = pull(remote)
        return SyncReport(
            pushed = a.pushed, pulled = b.pulled,
            segments = a.segments, buckets = b.buckets,
            skipped = a.skipped + b.skipped,
            errors = a.errors + b.errors
        )
    }

    private fun isAlreadyImported(name: String, size: Long): Boolean =
        store.getSetting("sync.seen.${sha256Hex(name.toByteArray()).take(24)}") == size.toString()

    private fun markImported(name: String, size: Long) {
        store.putSetting("sync.seen.${sha256Hex(name.toByteArray()).take(24)}", size.toString())
    }

    private fun resOf(name: String): Int = name.split('/').getOrNull(2)?.toIntOrNull() ?: 0
}
