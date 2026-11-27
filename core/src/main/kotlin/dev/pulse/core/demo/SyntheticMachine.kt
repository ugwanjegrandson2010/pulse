package dev.pulse.core.demo

import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.SpecSection
import dev.pulse.core.model.SpecValue
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.model.Snapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

enum class Workload(val title: String) {
    IDLE("Idle laptop"),
    DEVELOPER("Developer workstation"),
    BUILD("Compile / CI burst"),
    GAMING("Gaming load"),
    MEMORY_PRESSURE("Memory pressure"),
    THERMAL("Thermal throttling"),
    DISK_FILL("Disk almost full")
}

data class DemoScenario(
    val id: String,
    val title: String,
    val description: String,
    val workload: Workload,
    val seed: Long = 42,
    val cores: Int = 12,
    val memoryBytes: Long = 32L * 1024 * 1024 * 1024,
    val hasBattery: Boolean = true,
    val gpuName: String = "NVIDIA GeForce RTX 4070",
    val disks: List<Pair<String, Long>> = listOf("nvme0n1" to 1_000_204_886_016L),
    val volumes: List<Pair<String, Long>> = listOf("root" to 1_000_204_886_016L, "home" to 2_000_409_772_032L),
    val nics: List<String> = listOf("wlan0", "eth0"),
    val hostname: String = "atlas"
)

object ScenarioLibrary {
    val all: List<DemoScenario> = listOf(
        DemoScenario(
            "dev", "Developer workstation", "Twelve cores, 32 GB, a busy editor and containers.", Workload.DEVELOPER,
            cores = 12, hostname = "atlas"
        ),
        DemoScenario(
            "gaming", "Gaming rig", "High GPU load, fans audible, 165 Hz display.", Workload.GAMING,
            cores = 16, memoryBytes = 32L * 1024 * 1024 * 1024, gpuName = "AMD Radeon RX 7900 XT",
            hostname = "vulkan"
        ),
        DemoScenario(
            "pressure", "Memory pressure", "A 16 GB machine running out of headroom.", Workload.MEMORY_PRESSURE,
            cores = 8, memoryBytes = 16L * 1024 * 1024 * 1024, hostname = "nuc"
        ),
        DemoScenario(
            "thermal", "Thermal throttling", "Thin chassis under sustained all-core load.", Workload.THERMAL,
            cores = 14, memoryBytes = 24L * 1024 * 1024 * 1024, gpuName = "Apple M3 Pro", hostname = "studio"
        ),
        DemoScenario(
            "build", "Build server", "CI burst: all cores, heavy disk and network.", Workload.BUILD,
            cores = 32, memoryBytes = 64L * 1024 * 1024 * 1024, hasBattery = false,
            gpuName = "Integrated graphics", hostname = "forge"
        ),
        DemoScenario(
            "filled", "Disk almost full", "A 512 GB volume at 96 %.", Workload.DISK_FILL,
            cores = 8, memoryBytes = 16L * 1024 * 1024 * 1024,
            volumes = listOf("root" to 512_000_000_000L), hostname = "edge"
        )
    )

    fun byId(id: String): DemoScenario = all.firstOrNull { it.id == id } ?: all.first()
}

/**
 * Deterministic synthetic machine. Given the same scenario, seed and wall-clock second it always
 * produces the same numbers, which makes UI screenshots and regression tests reproducible.
 *
 * This is also the scenario engine from pulse-12: the workload profiles are exactly the fault
 * matrix (saturation, pressure, throttling, disk fill, CI burst).
 */
class SyntheticMachine(val scenario: DemoScenario) {

    private val startedAtMs = System.currentTimeMillis()
    private val rnd = java.util.Random(scenario.seed)
    private val processes: MutableList<ProcessSample> = buildProcesses()
    private val bootTimeMs = startedAtMs - 3L * 3600 * 1000 - 17 * 60 * 1000

    private val profile get() = scenario.workload

    fun snapshot(nowMs: Long = System.currentTimeMillis()): Snapshot {
        val t = elapsedSec(nowMs)
        val readings = LinkedHashMap<String, Reading>()
        fun put(id: String, value: Double?, unit: String = "") {
            if (value == null || !value.isFinite()) {
                readings[id] = Reading(id, null, MetricState.Unavailable("Synthetic probe has no value"), Provenance.ESTIMATED, nowMs)
            } else {
                readings[id] = Reading(id, value, MetricState.Ok, Provenance.ESTIMATED, nowMs)
            }
        }

        val cpu = cpuTotal(t)
        val cores = scenario.cores
        val prof = profile

        put("sys.uptime.sec", 3.0 * 3600 + 17 * 60 + t)
        put("sys.boot.time", bootTimeMs.toDouble())
        put("sys.proc.count", 214 + wave(t, 31.0, 1.3) * 9 + noise("proc", t) * 5)
        put("sys.thread.count", 1_380 + wave(t, 47.0, 2.1) * 90 + cpu * 4)
        put("sys.load.1m", cpu / 100.0 * cores * 0.92 + 0.15)
        put("cpu.total.pct", cpu)
        val user = cpu * (0.62 + 0.08 * wave(t, 33.0, 0.4))
        val system = cpu * (0.24 + 0.05 * wave(t, 29.0, 1.1))
        val iowait = cpu * (if (prof == Workload.BUILD || prof == Workload.DISK_FILL) 0.10 else 0.03)
        put("cpu.user.pct", user)
        put("cpu.system.pct", system)
        put("cpu.iowait.pct", iowait)
        put("cpu.irq.pct", cpu * 0.008)
        put("cpu.steal.pct", 0.0)
        val maxFreq = if (prof == Workload.THERMAL) 4_600.0 else 5_200.0
        val freq = 1_100 + (cpu / 100.0) * (maxFreq - 1_100) * (if (prof == Workload.THERMAL) 0.72 else 1.0)
        put("cpu.freq.max.mhz", maxFreq)
        put("cpu.freq.avg.mhz", freq * (0.94 + noise("freq", t) * 0.02))
        for (i in 0 until cores) {
            val skew = 0.72 + 0.55 * abs(noise("core$i", t))
            put("cpu.core.$i.pct", (cpu * skew).coerceIn(0.5, 100.0))
            put("cpu.core.$i.freq.mhz", (freq * (0.82 + 0.25 * abs(noise("cf$i", t)))).coerceAtMost(maxFreq))
        }
        val cpuTemp = if (prof == Workload.THERMAL) 92.0 + wave(t, 40.0, 0.2) * 3.5
        else 41.0 + cpu * 0.42 + noise("ctemp", t) * 0.8
        put("cpu.temp.pkg.c", cpuTemp.coerceIn(30.0, 101.0))
        put("cpu.power.w", 12.0 + cpu * 0.72)
        put("cpu.ctxswitch.rate", 12_000 + cpu * 1_100 + noise("ctx", t) * 900)
        put("cpu.throttle.pct", if (prof == Workload.THERMAL) 22.0 + wave(t, 60.0, 0.7) * 6 else 0.0)
        put("cpu.cache.l1.bytes", 12.0 * cores * 32 * 1024)
        put("cpu.cache.l2.bytes", 12.0 * 2.0 * 1024 * 1024)
        put("cpu.cache.l3.bytes", 32.0 * 1024 * 1024)

        val memTotal = scenario.memoryBytes.toDouble()
        val memRatio = when (prof) {
            Workload.MEMORY_PRESSURE -> 0.93 + wave(t, 180.0, 0.2) * 0.025
            Workload.GAMING -> 0.58 + wave(t, 240.0, 1.1) * 0.02
            Workload.BUILD -> 0.74 + wave(t, 200.0, 0.8) * 0.04
            Workload.THERMAL -> 0.63 + wave(t, 150.0, 1.5) * 0.02
            else -> 0.61 + wave(t, 260.0, 0.5) * 0.018
        }
        val used = memTotal * memRatio + noise("mem", t) * memTotal * 0.004
        val cached = memTotal * (0.17 + 0.02 * wave(t, 120.0, 1.0))
        put("mem.total.bytes", memTotal)
        put("mem.used.bytes", used.coerceIn(0.0, memTotal))
        put("mem.available.bytes", (memTotal - used).coerceAtLeast(0.0))
        put("mem.free.bytes", (memTotal - used - cached).coerceAtLeast(memTotal * 0.02))
        put("mem.cached.bytes", cached)
        put("mem.buffers.bytes", memTotal * 0.008)
        val swapTotal = if (scenario.memoryBytes >= 24L * 1024 * 1024 * 1024) memTotal * 0.25 else memTotal * 0.5
        put("mem.swap.total.bytes", swapTotal)
        put("mem.swap.used.bytes", if (prof == Workload.MEMORY_PRESSURE) swapTotal * 0.61 else swapTotal * 0.04)
        put("mem.swap.rate", if (prof == Workload.MEMORY_PRESSURE) 18_000_000.0 + noise("swap", t) * 6_000_000 else 0.0)
        put("mem.compressed.bytes", if (prof == Workload.MEMORY_PRESSURE) memTotal * 0.06 else 0.0)
        put("mem.cached.ratio", cached / memTotal * 100.0)
        put("mem.pressure.pct", when (prof) {
            Workload.MEMORY_PRESSURE -> 58.0 + wave(t, 70.0, 0.9) * 12.0
            else -> 2.0 + cpu * 0.05
        })
        put("mem.pagefault.rate", 320 + cpu * 90)
        put("mem.speed.mts", 6_000.0)
        put("mem.speed.configured.mts", if (prof == Workload.THERMAL) 5_200.0 else 6_000.0)
        put("mem.module.0.size.bytes", 16.0 * 1024 * 1024 * 1024)
        put("mem.module.1.size.bytes", 16.0 * 1024 * 1024 * 1024)
        put("mem.module.0.speed.mts", 6_000.0)
        put("mem.module.1.speed.mts", 6_000.0)

        val gpuBase = when (prof) {
            Workload.GAMING -> 88.0
            Workload.THERMAL -> 58.0
            Workload.BUILD -> 8.0
            Workload.IDLE -> 3.0
            else -> 22.0
        }
        val gpuUtil = (gpuBase + wave(t, 17.0, 0.3) * 8 + noise("gpu", t) * 3).coerceIn(0.0, 100.0)
        val vramTotal = 12.0 * 1024 * 1024 * 1024
        put("gpu.0.util.pct", gpuUtil)
        put("gpu.0.mem.total.bytes", vramTotal)
        put("gpu.0.mem.used.bytes", vramTotal * (0.18 + gpuUtil / 100.0 * 0.62))
        put("gpu.0.mem.shared.bytes", 0.0)
        put("gpu.0.temp.c", (if (prof == Workload.GAMING) 72.0 else 45.0) + gpuUtil * 0.14 + noise("gtemp", t) * 0.7)
        put("gpu.0.temp.mem.c", (if (prof == Workload.GAMING) 78.0 else 50.0) + gpuUtil * 0.12)
        put("gpu.0.power.w", 18.0 + gpuUtil * 2.1)
        put("gpu.0.clock.core.mhz", 900.0 + gpuUtil * 17.0)
        put("gpu.0.clock.mem.mhz", 10_500.0)
        put("gpu.0.fan.pct", (18.0 + gpuUtil * 0.55).coerceAtMost(100.0))
        put("gpu.0.engine.3d.pct", gpuUtil)
        put("gpu.0.engine.copy.pct", gpuUtil * 0.12)
        put("gpu.0.engine.decode.pct", if (prof == Workload.GAMING) 18.0 else 2.0)
        put("gpu.0.engine.encode.pct", 0.0)
        put("gpu.0.pcie.gen", 4.0)
        put("gpu.0.pcie.width", 16.0)

        val writeHeavy = prof == Workload.BUILD || prof == Workload.DISK_FILL
        for ((di, disk) in scenario.disks.withIndex()) {
            val read = (if (writeHeavy) 480e6 else 42e6) * (0.4 + abs(noise("dr$di", t))) + cpu * 1.1e6
            val write = (if (writeHeavy) 690e6 else 18e6) * (0.35 + abs(noise("dw$di", t))) + cpu * 0.7e6
            val busy = (read + write) / 1.4e7
            put("disk.${disk.first}.read.rate", read)
            put("disk.${disk.first}.write.rate", write)
            put("disk.${disk.first}.read.iops", read / 32_768.0)
            put("disk.${disk.first}.write.iops", write / 49_152.0)
            put("disk.${disk.first}.busy.pct", busy.coerceIn(0.0, 100.0))
            put("disk.${disk.first}.queue.depth", 1.0 + busy / 24.0)
            put("disk.${disk.first}.latency.ms", 0.08 + busy / 220.0)
            put("disk.${disk.first}.temp.c", 38.0 + busy * 0.22)
            put("disk.${disk.first}.smart.health", 0.0)
            put("disk.${disk.first}.smart.poh", 8_412.0)
            put("disk.${disk.first}.smart.reallocated", 0.0)
            put("disk.${disk.first}.smart.wear.pct", 4.0)
            put("disk.${disk.first}.smart.tbw.bytes", 41.2e12)
        }
        for ((vi, vol) in scenario.volumes.withIndex()) {
            val pct = when {
                prof == Workload.DISK_FILL && vi == 0 -> 96.2
                vi == 0 -> 68.4
                else -> 41.7
            } + wave(t, 900.0, vi.toDouble()) * 0.05
            put("vol.${vol.first}.used.pct", pct.coerceIn(0.0, 100.0))
            put("vol.${vol.first}.used.bytes", vol.second * pct / 100.0)
            put("vol.${vol.first}.free.bytes", vol.second * (100.0 - pct) / 100.0)
        }

        val netBase = when (prof) {
            Workload.BUILD -> 9.0e6
            Workload.GAMING -> 1.2e6
            Workload.IDLE -> 40e3
            else -> 620e3
        }
        var rxTotal = 0.0
        var txTotal = 0.0
        for ((ni, nic) in scenario.nics.withIndex()) {
            val factor = if (ni == 0) 1.0 else 0.35
            val rx = netBase * factor * (0.35 + abs(noise("rx$ni", t)))
            val tx = netBase * factor * 0.31 * (0.3 + abs(noise("tx$ni", t)))
            rxTotal += rx; txTotal += tx
            val link = if (nic.startsWith("wlan")) 866e6 else 1e9
            put("net.$nic.rx.rate", rx)
            put("net.$nic.tx.rate", tx)
            put("net.$nic.rx.packets", rx / 1_400.0)
            put("net.$nic.tx.packets", tx / 1_400.0)
            put("net.$nic.rx.errors", 0.0)
            put("net.$nic.rx.dropped", if (rx > link / 8) 1.0 else 0.0)
            put("net.$nic.link.speed", link)
            put("net.$nic.util.pct", (rx + tx) * 8 / link * 100.0)
        }
        put("net.total.rx.rate", rxTotal)
        put("net.total.tx.rate", txTotal)
        put("net.wifi.rssi.dbm", -44.0 - abs(noise("rssi", t)) * 18.0)
        put("net.wifi.snr.db", 38.0 + noise("snr", t) * 4.0)
        put("net.wifi.tx.rate", 780e6)

        if (scenario.hasBattery) {
            val battery = (78.0 - t / 900.0).coerceAtLeast(6.0)
            put("power.battery.pct", battery)
            put("power.battery.state", 2.0)
            put("power.battery.rate.w", if (prof == Workload.GAMING) 74.0 else 12.5)
            put("power.battery.health.pct", 91.4)
            put("power.battery.cycles", 208.0)
            put("power.battery.temp.c", 31.2 + gpuUtil * 0.05)
            put("power.battery.time.remaining", battery / 100.0 * 9.2 * 3600)
            put("power.ac.online", 0.0)
            put("power.system.w", if (prof == Workload.GAMING) 118.0 else 24.0)
        } else {
            put("power.ac.online", 1.0)
            put("power.system.w", 45.0 + cpu * 1.1)
        }

        put("thermal.zone.0.c", cpuTemp * 0.95)
        put("thermal.zone.1.c", 34.0 + gpuUtil * 0.1)
        put("thermal.fan.0.rpm", if (prof == Workload.GAMING || prof == Workload.BUILD) 2_100.0 + wave(t, 12.0, 0.4) * 180 else 720.0)
        put("thermal.fan.0.pct", if (prof == Workload.GAMING) 64.0 else 24.0)
        put("thermal.throttle.active", if (prof == Workload.THERMAL) 1.0 else 0.0)

        val updated = processes.map { p ->
            val share = processShare(p.name, cpu, t)
            p.copy(
                cpuPct = share * cpu / 100.0 * scenario.cores * processWeight(p.name),
                rssBytes = (p.rssBytes * (0.995 + abs(noise("rss${p.pid}", t)) * 0.01)).toLong(),
                readBytesPerSec = p.readBytesPerSec * (0.6 + abs(noise("pr${p.pid}", t))) * if (writeHeavy) 1.8 else 1.0,
                writeBytesPerSec = p.writeBytesPerSec * (0.6 + abs(noise("pw${p.pid}", t))) * if (writeHeavy) 2.2 else 1.0,
                gpuUtilPct = if (p.name.contains("chrome") || p.name.contains("game") || p.name.contains("Xwayland")) gpuUtil * 0.8 else 0.0
            )
        }.sortedByDescending { it.cpuPct }

        return Snapshot(
            atMs = nowMs,
            monoMs = t.roundToLong() * 1000,
            uptimeSec = 3.0 * 3600 + 17 * 60 + t,
            readings = readings,
            processes = updated,
            spec = spec(),
            hostname = scenario.hostname,
            platform = "Linux (synthetic)"
        )
    }

    fun history(series: String, fromSec: Long, toSec: Long, points: Int = 180): List<dev.pulse.core.metrics.HistoryPoint> {
        if (points <= 1) return emptyList()
        val step = (toSec - fromSec).toDouble() / (points - 1)
        val out = ArrayList<dev.pulse.core.metrics.HistoryPoint>(points)
        for (i in 0 until points) {
            val ts = (fromSec + i * step).roundToLong()
            val probe = snapshot(ts * 1000)
            val value = probe.value(series) ?: fallbackSignal(series, ts.toDouble())
            val spread = abs(value) * 0.06 + 0.2
            out += dev.pulse.core.metrics.HistoryPoint(
                ts, value, value - spread * abs(noise("lo$series", ts.toDouble())),
                value + spread * abs(noise("hi$series", ts.toDouble())), 1
            )
        }
        return out
    }

    fun spec(): SystemSpec {
        val memGb = scenario.memoryBytes / (1024 * 1024 * 1024)
        val sections = listOf(
            SpecSection("System", listOf(
                SpecValue("Hostname", scenario.hostname),
                SpecValue("Operating system", "Linux 6.11.0-pulse (Ubuntu 26.04 LTS)"),
                SpecValue("Machine", "x86_64 · UEFI · Secure Boot on", Provenance.REPORTED),
                SpecValue("Uptime", "3 h 17 min"),
                SpecValue("Time zone", java.util.TimeZone.getDefault().id)
            )),
            SpecSection("Processor", listOf(
                SpecValue("Model", if (scenario.workload == Workload.THERMAL) "Apple M3 Pro" else "AMD Ryzen 9 7900X 12-Core"),
                SpecValue("Logical cores", scenario.cores.toString()),
                SpecValue("Base / boost", "4.7 GHz / 5.6 GHz"),
                SpecValue("L2 / L3 cache", "12 MB / 64 MB"),
                SpecValue("Instruction sets", "x86-64-v3, AVX2, AVX-512", Provenance.REPORTED),
                SpecValue("Virtualization", "Enabled (AMD-V)", Provenance.REPORTED)
            )),
            SpecSection("Memory", listOf(
                SpecValue("Installed", "$memGb GB DDR5"),
                SpecValue("Configured speed", "6000 MT/s"),
                SpecValue("Modules", "2 × ${memGb / 2} GB · DIMM_A2, DIMM_B2"),
                SpecValue("Timings", "36-36-36-76", Provenance.MEASURED, sensitive = false),
                SpecValue("Serial numbers", "…hidden…", Provenance.MEASURED, sensitive = true)
            )),
            SpecSection("Graphics", listOf(
                SpecValue("GPU 0", scenario.gpuName),
                SpecValue("Dedicated memory", "12 GB GDDR6X"),
                SpecValue("Driver", "NVIDIA 555.42 / Mesa 24.2", Provenance.REPORTED),
                SpecValue("Display", "2560 × 1440 · 165 Hz · 10-bit", Provenance.REPORTED)
            )),
            SpecSection("Storage", listOf(
                SpecValue("Disk 0", "${scenario.disks.first().first} · 1 TB NVMe · SMART OK"),
                SpecValue("Power-on hours", "8,412 h"),
                SpecValue("Wear", "4 % used"),
                SpecValue("File system", "ext4 · LUKS2", Provenance.REPORTED)
            )),
            SpecSection("Network", listOf(
                SpecValue("Wireless", "wlan0 · Wi-Fi 6E · 6 GHz"),
                SpecValue("Wired", "eth0 · 1 Gbit/s"),
                SpecValue("MAC", "••:••:••:••:••:••", Provenance.MEASURED, sensitive = true),
                SpecValue("Local address", "192.168.1.24", Provenance.REPORTED)
            )),
            SpecSection("Power", listOf(
                SpecValue("Battery", if (scenario.hasBattery) "91.4 Wh design · 91 % health" else "No battery (desktop)"),
                SpecValue("AC adapter", if (scenario.hasBattery) "140 W USB-C PD" else "650 W ATX"),
                SpecValue("Cycles", if (scenario.hasBattery) "208" else "—")
            )),
            SpecSection("Security", listOf(
                SpecValue("Secure Boot", "Enabled"),
                SpecValue("Disk encryption", "LUKS2 (AES-XTS-512)"),
                SpecValue("Firewall", "nftables, default deny inbound", Provenance.REPORTED)
            ))
        )
        return SystemSpec(scenario.hostname, "Linux 6.11.0-pulse", sections, System.currentTimeMillis())
    }

    fun elapsedSec(nowMs: Long): Double = ((nowMs - startedAtMs).coerceAtLeast(0)) / 1000.0

    private fun cpuTotal(t: Double): Double {
        val (base, amp) = when (profile) {
            Workload.IDLE -> 6.0 to 4.0
            Workload.DEVELOPER -> 24.0 to 13.0
            Workload.GAMING -> 43.0 to 9.0
            Workload.MEMORY_PRESSURE -> 37.0 to 11.0
            Workload.THERMAL -> 76.0 to 8.0
            Workload.BUILD -> 87.0 to 6.0
            Workload.DISK_FILL -> 16.0 to 6.0
        }
        val slow = wave(t, 95.0, 0.4) * amp
        val fast = noise("cpu", t) * amp * 0.35
        val spike = if (profile == Workload.BUILD) max(0.0, sin(t / 47.0)) * 12.0 else 0.0
        return (base + slow + fast + spike).coerceIn(1.0, 99.5)
    }

    private fun wave(t: Double, period: Double, phase: Double): Double =
        sin(t / period * 2 * Math.PI + phase) * 0.6 + sin(t / (period * 0.37) * 2 * Math.PI + phase * 2) * 0.25

    private fun noise(key: String, t: Double): Double {
        val p = (key.hashCode() and 0xFFFF).toDouble() / 65535.0 * 6.28
        return sin(t * 0.7 + p) * 0.5 + sin(t * 1.93 + p * 2) * 0.3 + sin(t * 0.113 + p * 3) * 0.2
    }

    private fun processShare(name: String, cpu: Double, t: Double): Double {
        val base = when {
            name == "pulse" -> 2.2
            name.startsWith("chrome") -> 18.0
            name == "code" -> 12.0
            name.startsWith("docker") || name == "containerd" -> 9.0
            name == "rustc" || name == "cargo" -> if (profile == Workload.BUILD) 34.0 else 3.0
            name == "postgres" -> 7.0
            name == "ollama" -> if (profile == Workload.GAMING) 4.0 else 14.0
            name == "Xorg" || name == "Xwayland" -> 6.0
            name == "gnome-shell" -> 4.0
            name == "game" -> 22.0
            name == "node" -> 5.0
            else -> 0.8
        }
        return (base * (0.7 + abs(noise("ps$name", t)) * 0.6)).coerceAtLeast(0.05)
    }

    private fun processWeight(name: String): Double = when {
        name == "pulse" -> 0.4
        name.startsWith("systemd") -> 0.2
        else -> 1.0
    }

    private fun buildProcesses(): MutableList<ProcessSample> {
        val now = System.currentTimeMillis()
        val list = ArrayList<ProcessSample>()
        val names = listOf(
            Triple("chrome", "ugwanje", 1_840_000_000L),
            Triple("code", "ugwanje", 1_240_000_000L),
            Triple("Xwayland", "ugwanje", 640_000_000L),
            Triple("gnome-shell", "ugwanje", 520_000_000L),
            Triple("docker", "root", 460_000_000L),
            Triple("containerd", "root", 210_000_000L),
            Triple("postgres", "postgres", 380_000_000L),
            Triple("node", "ugwanje", 310_000_000L),
            Triple("pulse", "ugwanje", 96_000_000L),
            Triple("ollama", "ugwanje", 4_100_000_000L),
            Triple("firefox", "ugwanje", 720_000_000L),
            Triple("Slack", "ugwanje", 410_000_000L),
            Triple("rustc", "ugwanje", 620_000_000L),
            Triple("pipewire", "ugwanje", 48_000_000L),
            Triple("NetworkManager", "root", 32_000_000L),
            Triple("systemd", "root", 18_000_000L),
            Triple("systemd-journald", "root", 28_000_000L),
            Triple("sshd", "root", 12_000_000L),
            Triple("kworker/u32:4", "root", 0L),
            Triple("game", "ugwanje", 2_600_000_000L)
        )
        var pid = 1_120
        for ((i, n) in names.withIndex()) {
            list += ProcessSample(
                pid = pid.toLong(),
                ppid = if (i < 4) 1L else 1_100L,
                name = n.first,
                exePath = when (n.first) {
                    "pulse" -> "/opt/pulse/bin/pulse"
                    "chrome" -> "/usr/bin/google-chrome"
                    "code" -> "/usr/share/code/code"
                    else -> "/usr/bin/${n.first}"
                },
                cmdline = when (n.first) {
                    "pulse" -> "pulse --tray"
                    "chrome" -> "google-chrome --type=renderer --enable-features=VaapiVideoDecoder"
                    "code" -> "code --enable-smoke"
                    "rustc" -> "rustc --crate-name pulse_core --edition 2021"
                    "ollama" -> "ollama serve"
                    else -> n.first
                },
                user = n.second,
                state = if (n.first == "kworker/u32:4") ProcessState.IDLE else ProcessState.SLEEPING,
                cpuPct = 0.0,
                rssBytes = n.third,
                privateBytes = (n.third * 0.82).toLong(),
                virtualBytes = (n.third * 3.4).toLong(),
                threads = 4 + (i * 7) % 29,
                startTimeMs = now - (i + 1) * 137_000L - 3_600_000L,
                readBytesPerSec = if (n.first == "rustc") 8e6 else 180e3 * (i % 5),
                writeBytesPerSec = if (n.first == "rustc") 24e6 else 90e3 * (i % 4),
                gpuMemBytes = if (n.first == "chrome" || n.first == "game") 1_200_000_000L else null,
                gpuUtilPct = 0.0,
                netBytesPerSec = 24e3 * (i % 7)
            )
            pid += 7 + (i % 5) * 13
        }
        return list
    }

    private fun fallbackSignal(series: String, t: Double): Double {
        val h = (series.hashCode() and 0x7FFF).toDouble() / 0x7FFF
        val base = 20.0 + h * 60.0
        return (base + wave(t, 300.0 + h * 900.0, h * 6.0) * base * 0.25).coerceAtLeast(0.0)
    }
}
