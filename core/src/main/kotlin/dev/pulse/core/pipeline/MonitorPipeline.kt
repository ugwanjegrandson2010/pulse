package dev.pulse.core.pipeline

import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.metrics.RingBuffer
import dev.pulse.core.metrics.SeriesHistory
import dev.pulse.core.metrics.SeriesStats
import dev.pulse.core.model.CoverageEntry
import dev.pulse.core.model.CoverageReport
import dev.pulse.core.model.MetricDef
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import kotlin.math.abs

/** A platform probe returns final, already-rate-converted values. */
interface Probe {
    val platform: String
    val hostname: String
    fun collect(nowMs: Long): ProbeResult
    fun spec(nowMs: Long): SystemSpec?
    fun close() {}
}

data class ProbeResult(
    val readings: List<Reading>,
    val processes: List<ProcessSample> = emptyList()
)

data class PipelineStats(
    val ticks: Long = 0,
    val unknownSeries: Long = 0,
    val rejectedValues: Long = 0,
    val lastTickMs: Long = 0,
    val tickCostMs: Double = 0.0
)

/**
 * Validates, completes and stores every probe result. This is the only place that decides a
 * series may exist: an id that is not in [MetricRegistry] is dropped and counted, never guessed.
 */
class MonitorPipeline(
    private val ringCapacity: Int = 4096,
    private val staleAfterMs: Long = 5_000
) {
    private val rings = LinkedHashMap<String, RingBuffer>()
    private val lastSeen = HashMap<String, Long>()

    @Volatile
    var lastSnapshot: Snapshot = Snapshot.empty()

    @Volatile
    var stats: PipelineStats = PipelineStats()
        private set

    @Volatile
    var lastSpec: SystemSpec? = null
        private set

    fun ingest(result: ProbeResult, nowMs: Long, hostname: String, platform: String): Snapshot {
        val begin = System.nanoTime()
        var unknown = 0L
        var rejected = 0L
        val map = LinkedHashMap<String, Reading>()

        for (def in MetricRegistry.all()) {
            if (def.kind == dev.pulse.core.model.SeriesKind.TEXT) continue
            val reason = def.unavailableReason ?: "Not reported by this device"
            map[def.id] = Reading(def.id, null, MetricState.Unavailable(reason), def.provenance, nowMs)
        }

        for (r in result.readings) {
            val def = MetricRegistry.defOrNull(r.series)
            if (def == null) {
                unknown++
                continue
            }
            val raw = r.value
            if (raw == null) {
                map[r.series] = r
                lastSeen[r.series] = nowMs
                continue
            }
            val sanitized = def.sanitize(raw)
            if (sanitized == null) {
                rejected++
                map[r.series] = Reading(r.series, null, MetricState.Error("Value $raw outside ${def.min}..${def.max}"), r.provenance, nowMs)
            } else {
                map[r.series] = Reading(r.series, sanitized, MetricState.Ok, r.provenance, nowMs)
            }
            lastSeen[r.series] = nowMs
        }

        derive(map, nowMs)
        markStale(map, nowMs)

        for ((id, reading) in map) {
            val ring = rings.getOrPut(id) { RingBuffer(ringCapacity) }
            ring.append(nowMs, reading.value)
        }

        val defs = MetricRegistry.definitionsFor(map.keys)
        val entries = defs.map { def ->
            val r = map[def.id]
            CoverageEntry(def.id, r?.state ?: MetricState.Unavailable("Not reported"), r?.provenance ?: def.provenance)
        }
        val measured = entries.count { it.provenance == Provenance.MEASURED && it.state.isOk }
        val derived = entries.count { it.provenance == Provenance.DERIVED && it.state.isOk }
        val estimated = entries.count { it.provenance == Provenance.ESTIMATED && it.state.isOk }
        val unavailable = entries.count { it.state is MetricState.Unavailable }
        val errored = entries.count { it.state is MetricState.Error }
        val coverage = CoverageReport(entries.size, measured, derived, estimated, unavailable, errored, entries)

        val processes = result.processes
            .asSequence()
            .filter { it.pid > 0 && it.cpuPct.isFinite() && it.rssBytes >= 0 }
            .map { it.copy(cpuPct = it.cpuPct.coerceIn(0.0, 100.0 * 1024)) }
            .distinctBy { it.identity }
            .sortedByDescending { it.cpuPct }
            .toList()

        val snapshot = Snapshot(
            atMs = nowMs,
            monoMs = System.nanoTime() / 1_000_000,
            uptimeSec = map["sys.uptime.sec"]?.value ?: 0.0,
            readings = map,
            processes = processes,
            spec = lastSpec,
            coverage = coverage,
            hostname = hostname,
            platform = platform
        )
        lastSnapshot = snapshot
        val cost = (System.nanoTime() - begin) / 1e6
        val s = stats
        stats = PipelineStats(s.ticks + 1, s.unknownSeries + unknown, s.rejectedValues + rejected, nowMs, cost)
        return snapshot
    }

    fun publishSpec(spec: SystemSpec?) {
        lastSpec = spec
        if (spec != null) lastSnapshot = lastSnapshot.copy(spec = spec)
    }

    fun history(series: String, fromMs: Long = Long.MIN_VALUE): SeriesHistory =
        rings[series]?.copySince(fromMs) ?: SeriesHistory(LongArray(0), emptyArray(), ringCapacity)

    fun stats(series: String, fromMs: Long = Long.MIN_VALUE): SeriesStats =
        rings[series]?.stats(fromMs) ?: SeriesStats.EMPTY

    fun knownSeries(): Set<String> = rings.keys.toSet()

    fun value(series: String): Double? = lastSnapshot.value(series)

    private fun derive(map: MutableMap<String, Reading>, nowMs: Long) {
        fun sum(prefix: String, suffix: String): Double? {
            var total = 0.0
            var any = false
            for ((id, r) in map) {
                if (id == "${prefix}total.$suffix") continue
                if (id.startsWith(prefix) && id.endsWith(".$suffix")) {
                    val v = r.value ?: continue
                    total += v
                    any = true
                }
            }
            return if (any) total else null
        }

        fun setDerived(id: String, value: Double?, def: MetricDef? = MetricRegistry.defOrNull(id)) {
            if (def == null) return
            val sanitized = def.sanitize(value)
            map[id] = if (sanitized == null) {
                Reading(id, null, MetricState.Unavailable(def.unavailableReason ?: "Inputs unavailable"), Provenance.DERIVED, nowMs)
            } else {
                Reading(id, sanitized, MetricState.Ok, Provenance.DERIVED, nowMs)
            }
        }

        val rx = sum("net.", "rx.rate")
        val tx = sum("net.", "tx.rate")
        if (rx != null && rx > 0) setDerived("net.total.rx.rate", rx)
        if (tx != null && tx > 0) setDerived("net.total.tx.rate", tx)

        val total = map["mem.total.bytes"]?.value
        val available = map["mem.available.bytes"]?.value
        if (total != null && available != null) setDerived("mem.used.bytes", (total - available).coerceAtLeast(0.0))

        val cached = map["mem.cached.bytes"]?.value
        if (cached != null && total != null && total > 0) setDerived("mem.cached.ratio", cached / total * 100.0)

        if (map["cpu.total.pct"]?.value == null) {
            val cores = map.entries.filter { it.key.startsWith("cpu.core.") && it.key.endsWith(".pct") }
                .mapNotNull { it.value.value }
            if (cores.isNotEmpty()) setDerived("cpu.total.pct", cores.average())
        }

        val coreFreqs = map.entries.filter { it.key.startsWith("cpu.core.") && it.key.endsWith(".freq.mhz") }
            .mapNotNull { it.value.value }
        if (coreFreqs.isNotEmpty()) setDerived("cpu.freq.avg.mhz", coreFreqs.average())

        // Battery power sign convention: positive = discharging.
        val batteryPower = map["power.battery.rate.w"]?.value
        if (batteryPower != null) {
            val ac = map["power.ac.online"]?.value ?: 1.0
            val normalized = if (ac >= 0.5 && batteryPower < 0) abs(batteryPower) else batteryPower
            setDerived("power.battery.rate.w", normalized)
        }
        for ((id, def) in map.entries.map { it.key to MetricRegistry.defOrNull(it.key) }) {
            if (def?.kind == dev.pulse.core.model.SeriesKind.DERIVED && map[id]?.value == null) {
                // leave as unavailable, but make the reason actionable
                if (map[id]?.state !is MetricState.Error) {
                    map[id] = Reading(id, null, MetricState.Unavailable(def.unavailableReason ?: "Inputs unavailable on this device"), def.provenance, nowMs)
                }
            }
        }
    }

    private fun markStale(map: MutableMap<String, Reading>, nowMs: Long) {
        for ((id, reading) in map) {
            if (reading.value == null) continue
            val seen = lastSeen[id] ?: continue
            if (nowMs - seen > staleAfterMs) {
                map[id] = reading.copy(state = MetricState.Stale)
            }
        }
    }
}
