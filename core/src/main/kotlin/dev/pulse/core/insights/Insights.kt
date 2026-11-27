package dev.pulse.core.insights

import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.Snapshot
import dev.pulse.core.alerts.Severity
import dev.pulse.core.model.Format

data class Insight(
    val id: String,
    val severity: Severity,
    val title: String,
    val detail: String,
    val action: String?,
    val evidence: List<String>,
    /** Series the "investigate" action should open. */
    val series: String? = null
)

/**
 * Rule-based, evidence-first insights. Every claim is tied to a measured value printed in
 * [evidence], and nothing is inferred from a metric that is unavailable. When nothing is wrong,
 * the engine says so instead of inventing work.
 */
object InsightEngine {

    fun generate(snapshot: Snapshot, processes: List<ProcessSample> = snapshot.processes): List<Insight> {
        val out = ArrayList<Insight>()
        val cpu = snapshot.value("cpu.total.pct")
        val cores = processCores(snapshot)
        val topCpu = processes.maxByOrNull { it.cpuPct }
        val memTotal = snapshot.value("mem.total.bytes")
        val memUsed = snapshot.value("mem.used.bytes")
        val swapRate = snapshot.value("mem.swap.rate")
        val pressure = snapshot.value("mem.pressure.pct")

        if (cpu != null && cpu >= 85.0) {
            val share = topCpu?.let { p -> if (cpu > 0) " Top consumer is ${p.displayName} at ${Format.percent(p.cpuPct / cores, 0)} of the machine." else "" } ?: ""
            out += Insight(
                "cpu.saturated", if (cpu >= 95) Severity.CRITICAL else Severity.WARN,
                "CPU is saturated",
                "Machine-wide CPU has been at ${Format.percent(cpu, 1)}. Threads are queueing, so UI and I/O will feel slow.$share",
                "Open CPU detail", listOf("cpu.total.pct = ${Format.percent(cpu, 1)}", "logical cores = $cores"),
                "cpu.total.pct"
            )
        }

        if (memTotal != null && memUsed != null && memTotal > 0) {
            val ratio = memUsed / memTotal
            if (ratio >= 0.90) {
                val big = processes.sortedByDescending { it.rssBytes }.take(3)
                    .joinToString(", ") { "${it.displayName} ${Format.bytes(it.rssBytes.toDouble())}" }
                out += Insight(
                    "mem.pressure", if (ratio >= 0.96) Severity.CRITICAL else Severity.WARN,
                    "Memory is nearly full",
                    "Used memory is ${Format.bytes(memUsed)} of ${Format.bytes(memTotal)} (${Format.percent(ratio * 100, 0)}). " +
                        "The largest residents are $big. Reclaimable cache is already counted as available, so this is real pressure.",
                    "Open Memory detail", listOf("mem.used.bytes = ${Format.bytes(memUsed)}", "mem.total.bytes = ${Format.bytes(memTotal)}"),
                    "mem.used.bytes"
                )
            }
        }
        if (swapRate != null && swapRate > 10_000_000) {
            out += Insight(
                "mem.swap", Severity.WARN, "Swap is thrashing",
                "The system is moving ${Format.bytesPerSecond(swapRate)}, which means physical memory is exhausted and latency will spike.",
                "Open Memory detail", listOf("mem.swap.rate = ${Format.bytesPerSecond(swapRate)}"), "mem.swap.rate"
            )
        }
        if (pressure != null && pressure >= 40) {
            out += Insight(
                "mem.psi", Severity.WARN, "Processes are stalling on memory",
                "Memory pressure is ${Format.percent(pressure, 0)}: some tasks spent that fraction of recent time waiting for pages.",
                "Open Memory detail", listOf("mem.pressure.pct = ${Format.percent(pressure, 0)}"), "mem.pressure.pct"
            )
        }

        val gpuUtil = snapshot.value("gpu.0.util.pct")
        val gpuTemp = snapshot.value("gpu.0.temp.c")
        if (gpuUtil != null && gpuUtil >= 85) {
            out += Insight(
                "gpu.busy", Severity.INFO, "GPU is working hard",
                "GPU utilization is ${Format.percent(gpuUtil, 0)}${gpuTemp?.let { " at ${Format.temperature(it)}" } ?: ""}. " +
                    "If frame times are still good, the workload is GPU-bound by design, not by a fault.",
                "Open GPU detail", buildList {
                    add("gpu.0.util.pct = ${Format.percent(gpuUtil, 0)}")
                    if (gpuTemp != null) add("gpu.0.temp.c = ${Format.temperature(gpuTemp)}")
                }, "gpu.0.util.pct"
            )
        }

        // Volumes: any mount above 90 % full, with the worst one named.
        var worstVol: Pair<String, Double>? = null
        for ((key, reading) in snapshot.readings) {
            if (!key.startsWith("vol.") || !key.endsWith(".used.pct")) continue
            val v = reading.value ?: continue
            if (worstVol == null || v > worstVol!!.second) {
                worstVol = key.removePrefix("vol.").removeSuffix(".used.pct") to v
            }
        }
        worstVol?.let { (vol, pct) ->
            if (pct >= 90) {
                out += Insight(
                    "disk.full", if (pct >= 97) Severity.CRITICAL else Severity.WARN,
                    "Volume $vol is almost full",
                    "The volume is ${Format.percent(pct, 0)} full. At this level SQLite WAL checkpoints and application writes can fail, not just slow down.",
                    "Open Storage detail", listOf("vol.$vol.used.pct = ${Format.percent(pct, 0)}"), "vol.$vol.used.pct"
                )
            }
        }

        val battery = snapshot.value("power.battery.pct")
        val ac = snapshot.value("power.ac.online")
        if (battery != null && battery <= 20 && (ac == null || ac < 0.5)) {
            out += Insight(
                "battery.low", if (battery <= 8) Severity.CRITICAL else Severity.WARN,
                "Battery is low",
                "The battery is at ${Format.percent(battery, 0)} and the device is discharging. " +
                    "Reducing sampling to 2 s would roughly halve Pulse's own CPU cost, but only do that deliberately.",
                "Open Power settings", listOf("power.battery.pct = ${Format.percent(battery, 0)}"), "power.battery.pct"
            )
        }

        val throttle = snapshot.value("thermal.throttle.active")
        val cpuTemp = snapshot.value("cpu.temp.pkg.c")
        if ((throttle != null && throttle >= 0.5) || (cpuTemp != null && cpuTemp >= 90)) {
            out += Insight(
                "thermal", Severity.CRITICAL, "The device is thermally limited",
                "Sustained clocks are being capped" + (cpuTemp?.let { " at ${Format.temperature(it)}" } ?: "") +
                    ". Expect CPU-heavy work to take longer until the chassis cools.",
                "Open Thermal detail", buildList {
                    if (throttle != null) add("thermal.throttle.active = $throttle")
                    if (cpuTemp != null) add("cpu.temp.pkg.c = ${Format.temperature(cpuTemp)}")
                }, "cpu.temp.pkg.c"
            )
        }

        if (out.isEmpty()) {
            val measured = snapshot.availableCount
            out += Insight(
                "all.nominal", Severity.INFO, "No problems detected",
                "Every subsystem is inside its normal band. Pulse is reading $measured series and has nothing to recommend.",
                null, listOf("series available = $measured"), null
            )
        }
        return out.sortedByDescending { severityRank(it.severity) }
    }

    private fun severityRank(s: Severity) = when (s) { Severity.CRITICAL -> 2; Severity.WARN -> 1; Severity.INFO -> 0 }

    private fun processCores(snapshot: Snapshot): Int {
        val fromSeries = snapshot.value("cpu.cores")
        if (fromSeries != null && fromSeries >= 1) return fromSeries.toInt()
        val perCore = snapshot.readings.keys.count { it.startsWith("cpu.core.") && it.endsWith(".pct") }
        return perCore.coerceAtLeast(1)
    }

    fun stateLabel(state: MetricState): String = when (state) {
        is MetricState.Ok -> "OK"
        is MetricState.Stale -> "Stale"
        is MetricState.Unavailable -> "Unavailable"
        is MetricState.Error -> "Error"
    }
}
