package dev.pulse.core.metrics

import dev.pulse.core.model.MetricDef
import dev.pulse.core.model.MetricGroup
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Retention
import dev.pulse.core.model.SeriesKind
import dev.pulse.core.model.Unit

/**
 * The catalog from pulse-05, encoded. A probe may not emit an id that does not resolve here;
 * the sampler drops unknown ids and counts them as a defect.
 *
 * Dynamic ids (per core, per disk, per interface, per GPU) are resolved through [rules] and are
 * never inserted into [static], so a machine with 256 cores costs 256 definitions, not 256 map
 * entries that can never be evicted.
 */
object MetricRegistry {

    private val static = LinkedHashMap<String, MetricDef>()
    private val rules = mutableListOf<Rule>()

    private class Rule(val regex: Regex, val build: (MatchResult) -> MetricDef) {
        fun resolve(id: String): MetricDef? = regex.matchEntire(id)?.let(build)
    }

    private fun defOf(
        id: String,
        label: String,
        unit: Unit,
        kind: SeriesKind,
        group: MetricGroup,
        min: Double = 0.0,
        max: Double = Double.POSITIVE_INFINITY,
        precision: Int = 0,
        tier: Int = 0,
        provenance: Provenance = Provenance.MEASURED,
        cadenceMs: Long = 1_000,
        retention: Retention = Retention.TEN_SECONDS,
        unavailable: String? = null
    ) = MetricDef(id, label, unit, kind, group, min, max, precision, tier, provenance, cadenceMs, retention, unavailable)

    private fun m(
        id: String,
        label: String,
        unit: Unit,
        kind: SeriesKind,
        group: MetricGroup,
        min: Double = 0.0,
        max: Double = Double.POSITIVE_INFINITY,
        precision: Int = 0,
        tier: Int = 0,
        provenance: Provenance = Provenance.MEASURED,
        cadenceMs: Long = 1_000,
        retention: Retention = Retention.TEN_SECONDS,
        unavailable: String? = null
    ) {
        static[id] = defOf(id, label, unit, kind, group, min, max, precision, tier, provenance, cadenceMs, retention, unavailable)
    }

    private fun rule(pattern: String, build: (MatchResult) -> MetricDef) {
        rules += Rule(Regex(pattern), build)
    }

    init {
        system()
        cpu()
        memory()
        gpu()
        storage()
        network()
        power()
        thermal()
    }

    // ---------------- System ----------------
    private fun system() {
        m("sys.uptime.sec", "Uptime", Unit.SECONDS, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 1e10, 0, retention = Retention.ONE_MINUTE)
        m("sys.boot.time", "Boot time", Unit.EPOCH_MS, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 4e12, retention = Retention.NONE)
        m("sys.proc.count", "Processes", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 200_000.0, retention = Retention.ONE_MINUTE)
        m("sys.thread.count", "Threads", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 1_000_000.0, retention = Retention.ONE_MINUTE)
        m("sys.handle.count", "Handles", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 10_000_000.0,
            retention = Retention.ONE_MINUTE, unavailable = "Windows-only metric")
        m("sys.load.1m", "Load average (1 min)", Unit.RATIO, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 10_000.0, 2,
            retention = Retention.TEN_SECONDS, unavailable = "Load average is a Unix concept")
        m("sys.load.5m", "Load average (5 min)", Unit.RATIO, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 10_000.0, 2,
            retention = Retention.TEN_SECONDS, unavailable = "Load average is a Unix concept")
        m("sys.load.15m", "Load average (15 min)", Unit.RATIO, SeriesKind.GAUGE, MetricGroup.SYSTEM, 0.0, 10_000.0, 2,
            retention = Retention.TEN_SECONDS, unavailable = "Load average is a Unix concept")
    }

    // ---------------- CPU ----------------
    private fun cpu() {
        m("cpu.total.pct", "CPU utilization", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1)
        m("cpu.headroom.pct", "CPU headroom", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 100.0, 1, 0,
            Provenance.REPORTED, retention = Retention.TEN_SECONDS,
            unavailable = "Needs Android 16 (API 36) SystemHealthManager.getCpuHeadroom()")
        m("cpu.pressure.pct", "CPU pressure", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 100.0, 1, 0,
            Provenance.REPORTED, retention = Retention.TEN_SECONDS,
            unavailable = "Needs kernel pressure-stall information (/proc/pressure/cpu) or the elevated tier")
        m("cpu.own.pct", "Pulse CPU", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1,
            retention = Retention.ONE_MINUTE)
        m("cpu.user.pct", "User", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1, retention = Retention.ONE_MINUTE)
        m("cpu.system.pct", "System", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1, retention = Retention.ONE_MINUTE)
        m("cpu.iowait.pct", "I/O wait", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Not exposed on this platform")
        m("cpu.irq.pct", "IRQ", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1, retention = Retention.ONE_MINUTE)
        m("cpu.steal.pct", "Steal", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Only meaningful inside a virtual machine")
        m("cpu.freq.avg.mhz", "Average frequency", Unit.MEGAHERTZ, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 20_000.0, 0)
        m("cpu.freq.max.mhz", "Max frequency", Unit.MEGAHERTZ, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 20_000.0, 0, retention = Retention.NONE)
        m("cpu.temp.pkg.c", "Package temperature", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.CPU, -40.0, 150.0,
            unavailable = "Requires a kernel driver or hwmon exposure")
        m("cpu.volt.v", "Core voltage", Unit.VOLTS, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 5.0, 3, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Requires elevated sensor access")
        m("cpu.power.w", "Package power", Unit.WATTS, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 2_000.0, 1, 1,
            Provenance.REPORTED, retention = Retention.TEN_SECONDS, unavailable = "Requires RAPL or a vendor sensor")
        m("cpu.ctxswitch.rate", "Context switches", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, MetricGroup.CPU, 0.0, 1e9,
            retention = Retention.ONE_MINUTE)
        m("cpu.throttle.pct", "Throttle time", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1, 0,
            Provenance.ESTIMATED, retention = Retention.ONE_MINUTE)
        m("cpu.cache.l1.bytes", "L1 cache", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 1e10, retention = Retention.NONE)
        m("cpu.cache.l2.bytes", "L2 cache", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 1e10, retention = Retention.NONE)
        m("cpu.cache.l3.bytes", "L3 cache", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 1e10, retention = Retention.NONE)

        rule("""cpu\.core\.(\d+)\.pct""") { match ->
            defOf(match.value, "Core ${match.groupValues[1]}", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.CPU, 0.0, 100.0, 1)
        }
        rule("""cpu\.core\.(\d+)\.freq\.mhz""") { match ->
            defOf(match.value, "Core ${match.groupValues[1]} frequency", Unit.MEGAHERTZ, SeriesKind.GAUGE, MetricGroup.CPU, 0.0, 20_000.0,
                retention = Retention.ONE_MINUTE)
        }
        rule("""cpu\.temp\.core\.(\d+)\.c""") { match ->
            defOf(match.value, "Core ${match.groupValues[1]} temperature", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.CPU, -40.0, 150.0, 0, 1,
                retention = Retention.ONE_MINUTE)
        }
    }

    // ---------------- Memory ----------------
    private fun memory() {
        m("mem.total.bytes", "Installed memory", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1, retention = Retention.NONE)
        m("mem.used.bytes", "Used", Unit.BYTES, SeriesKind.DERIVED, MetricGroup.MEMORY, 0.0, 1e15, 1)
        m("mem.available.bytes", "Available", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1)
        m("mem.cached.bytes", "Cached", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1, retention = Retention.ONE_MINUTE)
        m("mem.buffers.bytes", "Buffers", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Linux-only memory class")
        m("mem.free.bytes", "Free", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1, retention = Retention.ONE_MINUTE)
        m("mem.swap.total.bytes", "Swap total", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1, retention = Retention.NONE)
        m("mem.swap.used.bytes", "Swap used", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1)
        m("mem.swap.rate", "Swap throughput", Unit.BYTES_PER_SECOND, SeriesKind.COUNTER, MetricGroup.MEMORY, 0.0, 1e12, 1)
        m("mem.compressed.bytes", "Compressed", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Requires zram or a compressed-memory pool")
        m("mem.cached.ratio", "Cache ratio", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.MEMORY, 0.0, 100.0, 1, 0,
            Provenance.ESTIMATED, retention = Retention.ONE_MINUTE)
        m("mem.pressure.pct", "Memory pressure", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 100.0, 1)
        m("mem.commit.bytes", "Commit charge", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 1e15, 1,
            retention = Retention.ONE_MINUTE, unavailable = "Windows-only metric")
        m("mem.pagefault.rate", "Page faults", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, MetricGroup.MEMORY, 0.0, 1e9,
            retention = Retention.ONE_MINUTE)
        m("mem.speed.mts", "Rated memory speed", Unit.MEGATRANSFERS_PER_SECOND, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 20_000.0,
            retention = Retention.NONE, unavailable = "Requires SMBIOS/SPD access")
        m("mem.speed.configured.mts", "Running memory speed", Unit.MEGATRANSFERS_PER_SECOND, SeriesKind.GAUGE, MetricGroup.MEMORY, 0.0, 20_000.0,
            retention = Retention.ONE_MINUTE, unavailable = "Requires SMBIOS access")

        for (suffix in listOf("size.bytes", "speed.mts", "timings", "slot", "manufacturer")) {
            val unit = when (suffix) {
                "size.bytes" -> Unit.BYTES
                "speed.mts" -> Unit.MEGATRANSFERS_PER_SECOND
                else -> Unit.TEXT
            }
            val kind = if (unit == Unit.TEXT) SeriesKind.TEXT else SeriesKind.GAUGE
            rule("""mem\.module\.(\d+)\.${Regex.escape(suffix)}""") { match ->
                defOf(match.value, "Module ${match.groupValues[1]} ${suffix.substringBefore('.')}", unit, kind, MetricGroup.MEMORY,
                    0.0, 1e15, retention = Retention.NONE, unavailable = "SMBIOS/SPD not exposed")
            }
        }
    }

    // ---------------- GPU ----------------
    private fun gpu() {
        rule("""gpu\.(\d+)\.util\.pct""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} utilization", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 100.0, 1)
        }
        rule("""gpu\.(\d+)\.mem\.used\.bytes""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} memory used", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 1e13, 1)
        }
        rule("""gpu\.(\d+)\.mem\.total\.bytes""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} memory", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 1e13, 1,
                retention = Retention.NONE)
        }
        rule("""gpu\.(\d+)\.mem\.shared\.bytes""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} shared memory", Unit.BYTES, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 1e13, 1,
                retention = Retention.ONE_MINUTE)
        }
        rule("""gpu\.(\d+)\.temp\.c""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} temperature", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.GPU, -40.0, 150.0)
        }
        rule("""gpu\.(\d+)\.temp\.mem\.c""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} memory temperature", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.GPU, -40.0, 150.0,
                retention = Retention.ONE_MINUTE)
        }
        rule("""gpu\.(\d+)\.power\.w""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} power", Unit.WATTS, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 2_000.0, 1)
        }
        rule("""gpu\.(\d+)\.clock\.core\.mhz""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} core clock", Unit.MEGAHERTZ, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 10_000.0,
                retention = Retention.ONE_MINUTE)
        }
        rule("""gpu\.(\d+)\.clock\.mem\.mhz""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} memory clock", Unit.MEGAHERTZ, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 30_000.0,
                retention = Retention.ONE_MINUTE)
        }
        rule("""gpu\.(\d+)\.fan\.pct""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} fan", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 100.0,
                retention = Retention.ONE_MINUTE)
        }
        for (engine in listOf("3d", "copy", "decode", "encode")) {
            rule("""gpu\.(\d+)\.engine\.${engine}\.pct""") { match ->
                defOf(match.value, "GPU ${match.groupValues[1]} ${engine.uppercase()} engine", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.GPU,
                    0.0, 100.0, 1, retention = if (engine == "3d") Retention.TEN_SECONDS else Retention.ONE_MINUTE)
            }
        }
        rule("""gpu\.(\d+)\.pcie\.gen""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} PCIe generation", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 10.0,
                retention = Retention.NONE)
        }
        rule("""gpu\.(\d+)\.pcie\.width""") { match ->
            defOf(match.value, "GPU ${match.groupValues[1]} PCIe width", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.GPU, 0.0, 32.0,
                retention = Retention.NONE)
        }
    }

    // ---------------- Storage ----------------
    private data class DiskMetric(val suffix: String, val unit: Unit, val kind: SeriesKind, val max: Double, val precision: Int, val label: String)
    private data class KernelSeries(val suffix: String, val unit: Unit, val kind: SeriesKind, val max: Double, val precision: Int)

    private fun storage() {
        val disk = listOf(
            DiskMetric("read.rate", Unit.BYTES_PER_SECOND, SeriesKind.COUNTER, 1e15, 1, "read throughput"),
            DiskMetric("write.rate", Unit.BYTES_PER_SECOND, SeriesKind.COUNTER, 1e15, 1, "write throughput"),
            DiskMetric("read.iops", Unit.IOPS, SeriesKind.COUNTER, 1e8, 0, "read IOPS"),
            DiskMetric("write.iops", Unit.IOPS, SeriesKind.COUNTER, 1e8, 0, "write IOPS"),
            DiskMetric("busy.pct", Unit.PERCENT, SeriesKind.DERIVED, 100.0, 1, "busy"),
            DiskMetric("queue.depth", Unit.COUNT, SeriesKind.GAUGE, 1e6, 0, "queue depth"),
            DiskMetric("latency.ms", Unit.MILLISECONDS, SeriesKind.DERIVED, 1e6, 1, "latency"),
            DiskMetric("temp.c", Unit.CELSIUS, SeriesKind.GAUGE, 150.0, 0, "temperature"),
            DiskMetric("smart.health", Unit.ENUM, SeriesKind.ENUM, 0.0, 0, "SMART health"),
            DiskMetric("smart.poh", Unit.HOURS, SeriesKind.GAUGE, 1e6, 0, "power-on hours"),
            DiskMetric("smart.reallocated", Unit.COUNT, SeriesKind.GAUGE, 1e9, 0, "reallocated sectors"),
            DiskMetric("smart.wear.pct", Unit.PERCENT, SeriesKind.GAUGE, 100.0, 1, "wear"),
            DiskMetric("smart.tbw.bytes", Unit.BYTES, SeriesKind.GAUGE, 1e16, 1, "total written")
        )
        for (d in disk) {
            rule("""disk\.([A-Za-z0-9_@:-]+)\.${Regex.escape(d.suffix)}""") { match ->
                defOf(match.value, "Disk ${d.label}", d.unit, d.kind, MetricGroup.STORAGE,
                    if (d.suffix == "temp.c") -40.0 else 0.0, d.max, d.precision,
                    retention = if (d.suffix.contains("rate") || d.suffix == "busy.pct") Retention.TEN_SECONDS else Retention.ONE_MINUTE,
                    unavailable = if (d.suffix.startsWith("smart")) "SMART requires an elevated probe" else null)
            }
        }
        val volumes = listOf(
            KernelSeries("used.bytes", Unit.BYTES, SeriesKind.GAUGE, 1e15, 1),
            KernelSeries("free.bytes", Unit.BYTES, SeriesKind.GAUGE, 1e15, 1),
            KernelSeries("used.pct", Unit.PERCENT, SeriesKind.DERIVED, 100.0, 1)
        )
        for (v in volumes) {
            rule("""vol\.([A-Za-z0-9_@:-]+)\.${Regex.escape(v.suffix)}""") { match ->
                defOf(match.value, "Volume ${match.groupValues[1]} ${v.suffix.substringBefore('.')}", v.unit, v.kind, MetricGroup.STORAGE,
                    0.0, v.max, v.precision, retention = Retention.ONE_MINUTE)
            }
        }
    }

    // ---------------- Network ----------------
    private fun network() {
        val metrics = listOf(
            KernelSeries("rx.rate", Unit.BYTES_PER_SECOND, SeriesKind.COUNTER, 1e15, 1),
            KernelSeries("tx.rate", Unit.BYTES_PER_SECOND, SeriesKind.COUNTER, 1e15, 1),
            KernelSeries("rx.packets", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, 1e9, 0),
            KernelSeries("tx.packets", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, 1e9, 0),
            KernelSeries("rx.errors", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, 1e9, 0),
            KernelSeries("rx.dropped", Unit.RATE_PER_SECOND, SeriesKind.COUNTER, 1e9, 0),
            KernelSeries("link.speed", Unit.BITS_PER_SECOND, SeriesKind.GAUGE, 1e12, 0),
            KernelSeries("util.pct", Unit.PERCENT, SeriesKind.DERIVED, 100.0, 1)
        )
        for (n in metrics) {
            rule("""net\.([A-Za-z0-9_@:-]+)\.${Regex.escape(n.suffix)}""") { match ->
                defOf(match.value, "Interface ${match.groupValues[1]} ${n.suffix.substringBefore('.')}", n.unit, n.kind, MetricGroup.NETWORK,
                    0.0, n.max, n.precision,
                    retention = if (n.suffix.contains("rate")) Retention.TEN_SECONDS else Retention.ONE_MINUTE)
            }
        }
        m("net.total.rx.rate", "Download", Unit.BYTES_PER_SECOND, SeriesKind.DERIVED, MetricGroup.NETWORK, 0.0, 1e15, 1)
        m("net.total.tx.rate", "Upload", Unit.BYTES_PER_SECOND, SeriesKind.DERIVED, MetricGroup.NETWORK, 0.0, 1e15, 1)
        m("net.wifi.rssi.dbm", "Wi-Fi signal", Unit.RATIO, SeriesKind.GAUGE, MetricGroup.NETWORK, -120.0, 0.0, 0,
            retention = Retention.TEN_SECONDS, unavailable = "Wi-Fi signal requires a wireless interface")
        m("net.wifi.snr.db", "Wi-Fi SNR", Unit.RATIO, SeriesKind.DERIVED, MetricGroup.NETWORK, 0.0, 100.0, 0, 0,
            Provenance.ESTIMATED, retention = Retention.ONE_MINUTE, unavailable = "Wi-Fi signal requires a wireless interface")
        m("net.wifi.tx.rate", "Wi-Fi link rate", Unit.BITS_PER_SECOND, SeriesKind.GAUGE, MetricGroup.NETWORK, 0.0, 1e11,
            retention = Retention.ONE_MINUTE, unavailable = "Wi-Fi link rate requires a wireless interface")
        m("net.connections.count", "Connections", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.NETWORK, 0.0, 1e6,
            retention = Retention.ONE_MINUTE, unavailable = "Requires elevated socket access")
    }

    // ---------------- Power ----------------
    private fun power() {
        m("power.battery.pct", "Battery", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.POWER, 0.0, 100.0, 1, retention = Retention.ONE_MINUTE)
        m("power.battery.state", "Battery state", Unit.ENUM, SeriesKind.ENUM, MetricGroup.POWER, retention = Retention.NONE)
        m("power.battery.rate.w", "Battery power", Unit.WATTS, SeriesKind.DERIVED, MetricGroup.POWER, -500.0, 500.0, 1, 0, Provenance.ESTIMATED)
        m("power.battery.health.pct", "Battery health", Unit.PERCENT, SeriesKind.DERIVED, MetricGroup.POWER, 0.0, 120.0, 1, retention = Retention.NONE)
        m("power.battery.cycles", "Battery cycles", Unit.COUNT, SeriesKind.GAUGE, MetricGroup.POWER, 0.0, 10_000.0, 0, 1,
            retention = Retention.NONE, unavailable = "Not exposed by this device")
        m("power.battery.temp.c", "Battery temperature", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.POWER, -40.0, 120.0, 1,
            retention = Retention.ONE_MINUTE)
        m("power.battery.time.remaining", "Time remaining", Unit.SECONDS, SeriesKind.GAUGE, MetricGroup.POWER, 0.0, 1e7, 0, 0,
            Provenance.REPORTED, retention = Retention.ONE_MINUTE)
        m("power.ac.online", "AC power", Unit.BOOLEAN, SeriesKind.BOOLEAN, MetricGroup.POWER, retention = Retention.NONE)
        m("power.system.w", "System power", Unit.WATTS, SeriesKind.GAUGE, MetricGroup.POWER, 0.0, 5_000.0, 1, 1,
            Provenance.REPORTED, unavailable = "Requires RAPL or a battery")
    }

    // ---------------- Thermal ----------------
    private fun thermal() {
        rule("""thermal\.zone\.(\d+)\.c""") { match ->
            defOf(match.value, "Thermal zone ${match.groupValues[1]}", Unit.CELSIUS, SeriesKind.GAUGE, MetricGroup.THERMAL, -40.0, 150.0, 0, 1,
                retention = Retention.ONE_MINUTE)
        }
        rule("""thermal\.fan\.(\d+)\.rpm""") { match ->
            defOf(match.value, "Fan ${match.groupValues[1]}", Unit.RPM, SeriesKind.GAUGE, MetricGroup.THERMAL, 0.0, 30_000.0, 0, 1,
                retention = Retention.ONE_MINUTE, unavailable = "Fan sensors usually require a driver")
        }
        rule("""thermal\.fan\.(\d+)\.pct""") { match ->
            defOf(match.value, "Fan ${match.groupValues[1]} duty", Unit.PERCENT, SeriesKind.GAUGE, MetricGroup.THERMAL, 0.0, 100.0, 0, 1,
                retention = Retention.ONE_MINUTE)
        }
        m("thermal.throttle.active", "Thermal throttling", Unit.BOOLEAN, SeriesKind.BOOLEAN, MetricGroup.THERMAL, 0.0, 1.0, 0, 0,
            Provenance.REPORTED)
    }

    // ---------------- API ----------------
    fun defOrNull(id: String): MetricDef? = static[id] ?: rules.firstNotNullOfOrNull { it.resolve(id) }

    fun require(id: String): MetricDef = defOrNull(id) ?: throw IllegalArgumentException("Unregistered series id: $id")

    fun isRegistered(id: String): Boolean = defOrNull(id) != null

    fun all(): List<MetricDef> = static.values.toList()

    fun staticCount(): Int = static.size

    fun dynamicRuleCount(): Int = rules.size

    fun byGroup(group: MetricGroup): List<MetricDef> = static.values.filter { it.group == group }

    fun definitionsFor(ids: Collection<String>): List<MetricDef> = ids.mapNotNull { defOrNull(it) }
}
