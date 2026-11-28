package dev.pulse.core.store

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.metrics.HistoryPoint

/**
 * A [Store] that keeps everything in memory for the lifetime of the process.
 *
 * It exists for two reasons. Android cannot run JDBC, so the phone build needs a [Store] that is
 * not [SqliteStore]; and it makes the [Store] contract testable without a database file.
 *
 * Nothing survives a restart, and [stats] reports that honestly: the byte count is the size of the
 * in-memory payload, not disk.
 */
class MemoryStore : Store {

    private data class Key(val origin: String, val series: String, val res: Int, val start: Long)

    private val lock = Any()
    private val chunks = LinkedHashMap<Key, Chunk>()
    private val labels = HashMap<String, String>()

    private val settings = HashMap<String, String>()
    private val specs = HashMap<String, String>()
    private val annotations = ArrayList<AnnotationRow>()
    private val actions = ArrayList<ActionRow>()
    private var nextAnnotationId = 1L

    // ---------------------------------------------------------------- write

    override fun write(chunk: Chunk) {
        if (chunk.count == 0) return
        synchronized(lock) {
            val key = Key(chunk.origin, chunk.series, chunk.resSec, chunk.startTs)
            val existing = chunks[key]
            // Same rule as the SQLite store: a shorter column never replaces a longer one.
            if (existing == null || chunk.count >= existing.count) chunks[key] = chunk
            labels.getOrPut(chunk.origin) { if (chunk.origin == "local") "This device" else chunk.origin }
        }
    }

    // ---------------------------------------------------------------- read

    override fun readSeries(series: String, fromSec: Long, toSec: Long, res: Int, origin: String): List<Bucket> =
        synchronized(lock) {
            val out = ArrayList<Bucket>()
            for (chunk in chunks.values) {
                if (chunk.origin != origin || chunk.series != series || chunk.resSec != res) continue
                if (chunk.startTs >= toSec || chunk.endTs <= fromSec) continue
                for (i in 0 until chunk.count) {
                    val avg = chunk.avg[i]
                    if (avg.isNaN()) continue
                    out += Bucket(
                        chunk.startTs + i.toLong() * res,
                        1,
                        avg.toDouble(),
                        chunk.min[i].toDouble(),
                        chunk.max[i].toDouble()
                    )
                }
            }
            out.sortBy { it.startSec }
            out
        }

    override fun readPoints(series: String, fromSec: Long, toSec: Long, res: Int, origin: String): List<HistoryPoint> =
        readSeries(series, fromSec, toSec, res, origin)
            .map { HistoryPoint(it.startSec, it.avg, it.min, it.max, it.count) }

    override fun availableResolutions(series: String): List<Int> = synchronized(lock) {
        chunks.values.asSequence().filter { it.series == series }.map { it.resSec }.distinct().sorted().toList()
    }

    override fun bestResolution(spanSec: Long): Int = when {
        spanSec <= 3 * 3600 -> 10
        spanSec <= 3 * 86_400 -> 60
        else -> 900
    }

    override fun exportChunks(fromSec: Long, toSec: Long, res: Int): List<Chunk> = synchronized(lock) {
        chunks.values
            .filter { it.resSec == res && it.startTs < toSec && it.endTs > fromSec }
            .sortedBy { it.startTs }
    }

    override fun originLabels(): Map<String, String> = synchronized(lock) { HashMap(labels) }

    override fun stats(): StoreStats = synchronized(lock) {
        var bytes = 0L
        for (chunk in chunks.values) bytes += chunk.count.toLong() * 3L * 4L // avg+min+max floats
        StoreStats(chunks.size.toLong(), chunks.values.asSequence().map { it.series }.distinct().count(), bytes)
    }

    // ---------------------------------------------------------------- settings and spec cache

    override fun putSetting(key: String, value: String) {
        synchronized(lock) { settings[key] = value }
    }

    override fun getSetting(key: String, default: String?): String? = synchronized(lock) {
        settings[key] ?: default
    }

    override fun putSpec(section: String, json: String) {
        synchronized(lock) { specs[section] = json }
    }

    override fun getSpec(section: String): String? = synchronized(lock) { specs[section] }

    // ---------------------------------------------------------------- annotations and audit

    override fun addAnnotation(atSec: Long, label: String, kind: String): Long = synchronized(lock) {
        val id = nextAnnotationId++
        annotations += AnnotationRow(id, atSec, label, kind)
        id
    }

    override fun annotations(fromSec: Long, toSec: Long): List<AnnotationRow> = synchronized(lock) {
        annotations.filter { it.atSec in fromSec..toSec }.sortedBy { it.atSec }
    }

    override fun logAction(pid: Long, start: Long, name: String, action: String, result: String, elevated: Boolean) {
        synchronized(lock) {
            actions += ActionRow(System.currentTimeMillis(), action, pid, name, result, elevated)
            while (actions.size > 500) actions.removeAt(0)
        }
    }

    override fun recentActions(limit: Int): List<ActionRow> = synchronized(lock) {
        actions.asReversed().take(limit)
    }

    // ---------------------------------------------------------------- maintenance

    override fun prune(nowSec: Long) {
        val cut = mapOf(10 to nowSec - 24 * 3600L, 60 to nowSec - 7 * 86_400L, 900 to nowSec - 90 * 86_400L)
        synchronized(lock) {
            val it = chunks.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val before = cut[entry.key.res] ?: continue
                if (entry.key.start < before) it.remove()
            }
        }
    }

    override fun close() {
        // Nothing to release: the payload is the JVM heap.
    }
}
