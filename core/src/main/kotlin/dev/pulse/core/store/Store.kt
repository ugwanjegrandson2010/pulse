package dev.pulse.core.store

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.metrics.ChunkSink
import dev.pulse.core.metrics.HistoryPoint

/**
 * The history store, as seen by everything above it.
 *
 * `:core` depends on this interface and on nothing else storage-shaped: the SQLite/JDBC
 * implementation lives in `:store-jdbc`, and a platform that cannot run JDBC (Android) supplies
 * its own implementation of the same contract. Nothing here mentions SQL, a driver, or a file.
 *
 * Implementations are expected to be thread-safe: the sampler writes on its own thread while the
 * UI reads.
 */
interface Store : ChunkSink, AutoCloseable {

    // ---------------------------------------------------------------- read

    /** Bucketed series for charts, at [res] seconds, filtered to one [origin]. */
    fun readSeries(series: String, fromSec: Long, toSec: Long, res: Int, origin: String = "local"): List<Bucket>

    /** Flattened points for the history screen, at [res] seconds. */
    fun readPoints(series: String, fromSec: Long, toSec: Long, res: Int, origin: String = "local"): List<HistoryPoint>

    /** Resolutions this store actually holds for [series], finest first. */
    fun availableResolutions(series: String): List<Int>

    /** The coarsest resolution whose point count stays within a sane chart budget for [spanSec]. */
    fun bestResolution(spanSec: Long): Int

    /** Immutable segments in a window, for export. */
    fun exportChunks(fromSec: Long, toSec: Long, res: Int): List<Chunk>

    /** Origin UUID → human label, for the device picker. */
    fun originLabels(): Map<String, String>

    fun stats(): StoreStats

    // ---------------------------------------------------------------- settings and spec cache

    fun putSetting(key: String, value: String)
    fun getSetting(key: String, default: String? = null): String?
    fun putSpec(section: String, json: String)
    fun getSpec(section: String): String?

    // ---------------------------------------------------------------- annotations and audit

    fun addAnnotation(atSec: Long, label: String, kind: String = "user"): Long
    fun annotations(fromSec: Long, toSec: Long): List<AnnotationRow>

    /** Every process action is recorded before the UI reports it. */
    fun logAction(pid: Long, start: Long, name: String, action: String, result: String, elevated: Boolean)
    fun recentActions(limit: Int = 50): List<ActionRow>

    // ---------------------------------------------------------------- maintenance

    /** Drops buckets past their retention horizon. */
    fun prune(nowSec: Long)
}

data class StoreStats(val chunks: Long, val series: Int, val bytes: Long)
data class AnnotationRow(val id: Long, val atSec: Long, val label: String, val kind: String)
data class ActionRow(val atMs: Long, val action: String, val pid: Long, val name: String, val result: String, val elevated: Boolean)
