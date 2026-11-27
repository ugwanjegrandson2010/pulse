package dev.pulse.core.model

/** One series value at one instant. `value == null` means a gap with an explanation in [state]. */
data class Reading(
    val series: String,
    val value: Double?,
    val state: MetricState,
    val provenance: Provenance,
    val atMs: Long
) {
    companion object {
        fun ok(series: String, value: Double, atMs: Long, provenance: Provenance = Provenance.MEASURED) =
            Reading(series, value, MetricState.Ok, provenance, atMs)

        fun unavailable(series: String, reason: String, atMs: Long) =
            Reading(series, null, MetricState.Unavailable(reason), Provenance.MEASURED, atMs)
    }
}

enum class ProcessState { RUNNING, SLEEPING, STOPPED, ZOMBIE, IDLE, UNKNOWN }

/**
 * A process row. CPU is expressed in percent of one core, so a process using four full cores
 * reads 400 %. The UI divides by core count when it shows "of machine".
 */
data class ProcessSample(
    val pid: Long,
    val ppid: Long,
    val name: String,
    val exePath: String?,
    val cmdline: String?,
    val user: String?,
    val state: ProcessState,
    val cpuPct: Double,
    val rssBytes: Long,
    val privateBytes: Long,
    val virtualBytes: Long,
    val threads: Int,
    val startTimeMs: Long,
    val readBytesPerSec: Double = 0.0,
    val writeBytesPerSec: Double = 0.0,
    val gpuMemBytes: Long? = null,
    val gpuUtilPct: Double? = null,
    val netBytesPerSec: Double? = null
) {
    /** Stable identity: pid alone is reused by the OS, pid + start time is not. */
    val identity: String get() = "$pid@$startTimeMs"

    val displayName: String get() = name.ifBlank { "pid $pid" }
}

data class SpecValue(
    val label: String,
    val value: String,
    val provenance: Provenance = Provenance.MEASURED,
    val sensitive: Boolean = false
)

data class SpecSection(
    val title: String,
    val rows: List<SpecValue>,
    val note: String? = null
)

data class SystemSpec(
    val hostname: String,
    val osName: String,
    val sections: List<SpecSection>,
    val collectedAtMs: Long
)

data class CoverageEntry(val series: String, val state: MetricState, val provenance: Provenance)

data class CoverageReport(
    val total: Int,
    val measured: Int,
    val derived: Int,
    val estimated: Int,
    val unavailable: Int,
    val errored: Int,
    val entries: List<CoverageEntry>
) {
    val availablePct: Double
        get() = if (total == 0) 0.0 else (total - unavailable - errored) * 100.0 / total

    companion object {
        val EMPTY = CoverageReport(0, 0, 0, 0, 0, 0, emptyList())
    }
}

/** Immutable view of the machine at one instant. Published at most once per second. */
data class Snapshot(
    val atMs: Long,
    val monoMs: Long,
    val uptimeSec: Double,
    val readings: Map<String, Reading>,
    val processes: List<ProcessSample> = emptyList(),
    val spec: SystemSpec? = null,
    val coverage: CoverageReport = CoverageReport.EMPTY,
    val hostname: String = "",
    val platform: String = ""
) {
    fun reading(series: String): Reading =
        readings[series] ?: Reading(series, null, MetricState.Unavailable("Not reported on this device"), Provenance.MEASURED, atMs)

    fun value(series: String): Double? = readings[series]?.value

    fun pct(series: String): Double = readings[series]?.value ?: Double.NaN

    val availableCount: Int get() = readings.values.count { it.value != null }

    companion object {
        fun empty(nowMs: Long = 0) = Snapshot(nowMs, 0, 0.0, emptyMap())
    }
}
