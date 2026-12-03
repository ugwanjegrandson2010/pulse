package dev.pulse.platform

import dev.pulse.core.metrics.RateMeter
import dev.pulse.core.model.Format
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.SpecSection
import dev.pulse.core.model.SpecValue
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import oshi.SystemInfo
import java.util.Locale

/**
 * Windows and macOS probe backed by OSHI. OSHI reads Win32 PDH/WMI and Darwin sysctl/IOKit, so
 * drivers and extra privileges are not required for the metrics below. What the OS genuinely
 * does not expose generically (per-process GPU, per-disk SMART on Windows without elevation)
 * is left absent; the catalogue then shows it as unavailable rather than inventing a number.
 *
 * This file compiles and ships on every JVM desktop platform; Linux prefers [LinuxProbe],
 * which needs no native library and exposes more (SMBIOS module speeds, RAPL, hwmon, DRM).
 */
class OshiProbe : Probe {

    private val si = SystemInfo()
    private val hal = si.hardware

    override val platform: String =
        si.operatingSystem.family.ifBlank { System.getProperty("os.name") }

    override val hostname: String = runCatching {
        java.net.InetAddress.getLocalHost().hostName
    }.getOrDefault("localhost")

    private var lastTicks: LongArray? = null
    private var lastCoreTicks: Array<LongArray>? = null
    private val cpuRate = RateMeter(maxGapMs = 15_000, smoothing = 0.3)
    private val processCpu = HashMap<String, Double>()
    private val processIo = HashMap<String, Triple<Double, Double, Long>>()
    private var specCache: SystemSpec? = null
    private var specAt = 0L

    override fun collect(nowMs: Long): ProbeResult {
        val readings = ArrayList<Reading>(128)
        fun put(id: String, v: Double?) {
            if (v != null && v.isFinite()) readings += Reading.ok(id, v, nowMs)
        }
        val os = si.operatingSystem
        put("sys.uptime.sec", os.systemUptime.toDouble())
        put("sys.boot.time", (nowMs - os.systemUptime * 1000.0))
        // OSHI returns -1 for a window the platform cannot provide (Windows), so each value is
        // emitted only when it is real; the three windows are independent readings.
        runCatching { si.hardware.processor.getSystemLoadAverage(3) }.getOrNull()?.let { load ->
            val ids = arrayOf("sys.load.1m", "sys.load.5m", "sys.load.15m")
            for (i in ids.indices) {
                val v = load.getOrNull(i) ?: continue
                if (v >= 0.0) put(ids[i], v)
            }
        }

        collectCpu(nowMs, ::put)
        collectMemory(::put)
        collectStorage(::put)
        collectNetwork(nowMs, ::put)
        collectSensors(::put)
        collectGraphics(::put)

        val processes = collectProcesses(nowMs)
        put("sys.proc.count", processes.size.toDouble())
        put("sys.thread.count", processes.sumOf { it.threads }.toDouble())
        return ProbeResult(readings, processes)
    }

    private fun collectCpu(nowMs: Long, put: (String, Double?) -> Unit) {
        val cpu = hal.processor
        val ticks = runCatching { cpu.systemCpuLoadTicks }.getOrNull()
        val prev = lastTicks
        if (ticks != null && prev != null) {
            val total = runCatching { cpu.getSystemCpuLoadBetweenTicks(prev) * 100.0 }.getOrNull()
            if (total != null && total >= 0) put("cpu.total.pct", total.coerceIn(0.0, 100.0))
            // Per-state shares from the same tick array: index 0..7 in OSHI order
            // (user, nice, system, idle, iowait, irq, softirq, steal).
            val dt = ticks.indices.sumOf { (ticks[it] - prev[it]).coerceAtLeast(0L) }
            if (dt > 0) {
                fun share(i: Int) = (ticks[i] - prev[i]).coerceAtLeast(0L) * 100.0 / dt
                runCatching {
                    put("cpu.user.pct", (share(0) + share(1)).coerceIn(0.0, 100.0))
                    put("cpu.system.pct", (share(2) + share(5) + share(6)).coerceIn(0.0, 100.0))
                    put("cpu.iowait.pct", share(4).coerceIn(0.0, 100.0))
                    put("cpu.irq.pct", (share(5) + share(6)).coerceIn(0.0, 100.0))
                    put("cpu.steal.pct", share(7).coerceIn(0.0, 100.0))
                }
            }
        }
        if (ticks != null) lastTicks = ticks

        val coreTicks = runCatching { cpu.processorCpuLoadTicks }.getOrNull()
        val prevCores = lastCoreTicks
        if (coreTicks != null && prevCores != null && prevCores.size == coreTicks.size) {
            for (i in coreTicks.indices) {
                val pct = runCatching { cpu.getProcessorCpuLoadBetweenTicks(prevCores)[i] * 100.0 }.getOrNull() ?: continue
                if (pct.isFinite()) put("cpu.core.$i.pct", pct.coerceIn(0.0, 100.0))
            }
        }
        if (coreTicks != null) lastCoreTicks = coreTicks

        runCatching {
            val freqs = cpu.currentFreq
            var sum = 0.0
            var n = 0
            for ((i, hz) in freqs.withIndex()) {
                if (hz <= 0) continue
                put("cpu.core.$i.freq.mhz", hz / 1e6)
                sum += hz / 1e6
                n++
            }
            if (n > 0) put("cpu.freq.avg.mhz", sum / n)
            val max = cpu.maxFreq
            if (max > 0) put("cpu.freq.max.mhz", max / 1e6)
        }

        val ident = runCatching { cpu.processorIdentifier }.getOrNull()
        runCatching {
            val logical = cpu.logicalProcessorCount
            if (logical > 0) put("cpu.logical.count", logical.toDouble())
            val physical = cpu.physicalProcessorCount
            if (physical > 0) put("cpu.physical.count", physical.toDouble())
        }
        if (ident != null) {
            @Suppress("UNUSED_VARIABLE")
            val name = ident.name
        }
        put("cpu.ctxswitch.rate", null)
        put("cpu.throttle.pct", null)
    }

    private fun collectMemory(put: (String, Double?) -> Unit) {
        val mem = hal.memory
        val total = mem.total.toDouble()
        if (total <= 0) return
        val available = mem.available.toDouble()
        put("mem.total.bytes", total)
        put("mem.available.bytes", available)
        put("mem.used.bytes", (total - available).coerceAtLeast(0.0))
        put("mem.cached.ratio", null)
        val vm = mem.virtualMemory
        put("mem.swap.total.bytes", vm.swapTotal.toDouble())
        put("mem.swap.used.bytes", vm.swapUsed.toDouble())
    }

    private fun collectStorage(put: (String, Double?) -> Unit) {
        val seen = HashSet<String>()
        for (store in si.operatingSystem.fileSystem.fileStores) {
            val total = runCatching { store.totalSpace }.getOrDefault(0L)
            if (total <= 0) continue
            val usable = runCatching { store.usableSpace }.getOrDefault(0L)
            val used = (total - usable).coerceAtLeast(0L)
            val key = volumeKey(runCatching { store.mount }.getOrDefault(store.name))
            if (!seen.add(key)) continue
            put("vol.$key.used.bytes", used.toDouble())
            put("vol.$key.free.bytes", usable.toDouble())
            put("vol.$key.used.pct", used * 100.0 / total)
        }
    }

    private fun collectNetwork(nowMs: Long, put: (String, Double?) -> Unit) {
        for (nif in hal.networkIFs) {
            runCatching { nif.updateAttributes() }
            val name = runCatching { nif.name }.getOrDefault("").replace(Regex("[^A-Za-z0-9_.:-]"), "_")
            if (name.isBlank() || name == "lo" || name == "Loopback Pseudo-Interface 1") continue
            val rx = runCatching { nif.bytesRecv.toDouble() }.getOrDefault(0.0)
            val tx = runCatching { nif.bytesSent.toDouble() }.getOrDefault(0.0)
            val rxRate = cpuRate.update("net.$name.rx", rx, nowMs) ?: 0.0
            val txRate = cpuRate.update("net.$name.tx", tx, nowMs) ?: 0.0
            put("net.$name.rx.rate", rxRate)
            put("net.$name.tx.rate", txRate)
            val speed = runCatching { nif.speed }.getOrDefault(0L)
            if (speed > 0) {
                put("net.$name.link.speed", speed.toDouble())
                put("net.$name.util.pct", ((rxRate + txRate) * 8 / speed * 100).coerceIn(0.0, 100.0))
            }
        }
        val conns = runCatching { si.operatingSystem.networkParams }.getOrNull()
        if (conns != null) put("net.connections.count", null)
    }

    private fun collectSensors(put: (String, Double?) -> Unit) {
        val sensors = runCatching { hal.sensors }.getOrNull() ?: return
        runCatching { sensors.cpuTemperature }.getOrNull()?.takeIf { it > 0 }?.let { put("cpu.temp.pkg.c", it) }
        runCatching { sensors.cpuVoltage }.getOrNull()?.takeIf { it > 0 }?.let { put("cpu.volt.v", it) }
        runCatching { sensors.fanSpeeds }.getOrNull()?.forEachIndexed { i, rpm ->
            if (rpm > 0) put("thermal.fan.$i.rpm", rpm.toDouble())
        }
    }

    private fun collectGraphics(put: (String, Double?) -> Unit) {
        val cards = runCatching { hal.graphicsCards }.getOrNull() ?: return
        for ((i, card) in cards.withIndex()) {
            val vram = runCatching { card.getVRam() }.getOrDefault(0L)
            if (vram > 0) put("gpu.$i.mem.total.bytes", vram.toDouble())
        }
    }

    private fun collectProcesses(nowMs: Long): List<ProcessSample> {
        val list = runCatching { si.operatingSystem.processes }.getOrNull() ?: return emptyList()
        val out = ArrayList<ProcessSample>(list.size)
        for (p in list) {
            val pid = runCatching { p.processID.toLong() }.getOrNull() ?: continue
            if (pid <= 0) continue
            val start = runCatching { p.startTime }.getOrDefault(0L)
            val identity = "$pid@$start"
            val cpuMs = runCatching { p.userTime + p.kernelTime }.getOrDefault(0L).toDouble()
            val rateMs = cpuRate.update("proc.$identity.cpu", cpuMs, nowMs)
            val cpuPct = ((rateMs ?: 0.0) / 10.0).coerceIn(0.0, 100.0 * 1024)
            processCpu[identity] = cpuPct

            val read = runCatching { p.bytesRead.toDouble() }.getOrDefault(0.0)
            val write = runCatching { p.bytesWritten.toDouble() }.getOrDefault(0.0)
            val prev = processIo[identity]
            val readRate = if (prev != null) (read - prev.first).coerceAtLeast(0.0) / ((nowMs - prev.third).coerceAtLeast(1) / 1000.0) else 0.0
            val writeRate = if (prev != null) (write - prev.second).coerceAtLeast(0.0) / ((nowMs - prev.third).coerceAtLeast(1) / 1000.0) else 0.0
            processIo[identity] = Triple(read, write, nowMs)

            val state = when (runCatching { p.state.name }.getOrDefault("")) {
                "RUNNING" -> ProcessState.RUNNING
                "SLEEPING", "WAITING" -> ProcessState.SLEEPING
                "STOPPED", "SUSPENDED" -> ProcessState.STOPPED
                "ZOMBIE" -> ProcessState.ZOMBIE
                "NEW" -> ProcessState.IDLE
                else -> ProcessState.UNKNOWN
            }
            out += ProcessSample(
                pid = pid,
                ppid = runCatching { p.parentProcessID.toLong() }.getOrDefault(0L),
                name = runCatching { p.name }.getOrDefault("pid $pid").ifBlank { "pid $pid" },
                exePath = runCatching { p.path }.getOrNull(),
                cmdline = runCatching { p.commandLine }.getOrNull()?.take(512),
                user = runCatching { p.user }.getOrNull(),
                state = state,
                cpuPct = cpuPct,
                rssBytes = runCatching { p.residentSetSize }.getOrDefault(0L),
                privateBytes = 0L,
                virtualBytes = runCatching { p.virtualSize }.getOrDefault(0L),
                threads = runCatching { p.threadCount }.getOrDefault(1).coerceAtLeast(1),
                startTimeMs = start,
                readBytesPerSec = readRate,
                writeBytesPerSec = writeRate
            )
        }
        if (processCpu.size > 4096) {
            val alive = out.map { it.identity }.toHashSet()
            processCpu.keys.retainAll(alive)
            processIo.keys.retainAll(alive)
        }
        return out.sortedByDescending { it.cpuPct }
    }

    override fun spec(nowMs: Long): SystemSpec? {
        specCache?.let { if (nowMs - specAt < 5 * 60_000) return it }
        val os = si.operatingSystem
        val cs = runCatching { hal.computerSystem }.getOrNull()
        val cpu = hal.processor
        val ident = runCatching { cpu.processorIdentifier }.getOrNull()
        val mem = hal.memory
        val sections = ArrayList<SpecSection>()

        sections += SpecSection("System", listOfNotNull(
            SpecValue("Hostname", hostname),
            SpecValue("Operating system", listOfNotNull(os.family, os.versionInfo?.version).joinToString(" ").trim()),
            SpecValue("Bitness", "${os.bitness}-bit"),
            SpecValue("Manufacturer", cs?.manufacturer ?: "—", Provenance.REPORTED),
            SpecValue("Model", cs?.model ?: "—", Provenance.REPORTED),
            SpecValue("Serial", cs?.serialNumber?.let { Format.maskIdentifier(it) } ?: "—", Provenance.REPORTED, sensitive = true),
            SpecValue("Firmware", cs?.firmware?.let { listOfNotNull(it.manufacturer, it.version).joinToString(" ") } ?: "—", Provenance.REPORTED),
            SpecValue("Board", cs?.baseboard?.let { listOfNotNull(it.manufacturer, it.model).joinToString(" ") } ?: "—", Provenance.REPORTED),
            SpecValue("Time zone", java.util.TimeZone.getDefault().id)
        ))

        sections += SpecSection("Processor", listOfNotNull(
            SpecValue("Model", ident?.name ?: "—"),
            SpecValue("Vendor", ident?.vendor ?: "—", Provenance.REPORTED),
            SpecValue("Physical / logical cores", "${cpu.physicalProcessorCount} / ${cpu.logicalProcessorCount}"),
            SpecValue("Max frequency", if (cpu.maxFreq > 0) "%.2f GHz".format(Locale.ROOT, cpu.maxFreq / 1e9) else "—"),
            SpecValue("Identifier", ident?.processorID ?: "—", Provenance.REPORTED, sensitive = true)
        ))

        sections += SpecSection("Memory", listOfNotNull(
            SpecValue("Installed", Format.bytesIec(mem.total.toDouble())),
            SpecValue("Page size", Format.bytesIec(mem.pageSize.toDouble())),
            SpecValue("Swap", "${Format.bytesIec(mem.virtualMemory.swapTotal.toDouble())} total")
        ))

        val cards = runCatching { hal.graphicsCards }.getOrNull() ?: emptyList()
        if (cards.isNotEmpty()) {
            sections += SpecSection("Graphics", cards.mapIndexed { i, card ->
                SpecValue("GPU $i", buildString {
                    append(card.name)
                    val vram = runCatching { card.getVRam() }.getOrDefault(0L)
                    if (vram > 0) append(" · ${Format.bytesIec(vram.toDouble())} VRAM")
                    runCatching { card.vendor }.getOrNull()?.let { append(" · $it") }
                })
            })
        }

        val stores = si.operatingSystem.fileSystem.fileStores.filter { it.totalSpace > 0 }.take(8)
        if (stores.isNotEmpty()) {
            sections += SpecSection("Storage", stores.map { s ->
                SpecValue(s.name, "${s.type.ifBlank { "volume" }} · ${s.mount} · ${Format.bytesIec(s.totalSpace.toDouble())}")
            })
        }

        val nets = hal.networkIFs.filter { runCatching { it.macaddr }.getOrDefault("").isNotBlank() }.take(8)
        if (nets.isNotEmpty()) {
            sections += SpecSection("Network", nets.map { n ->
                val speed = runCatching { n.speed }.getOrDefault(0L)
                SpecValue(n.name, "${if (speed > 0) "${speed / 1_000_000} Mbit/s" else "link speed unknown"} · ${Format.maskMac(runCatching { n.macaddr }.getOrNull())}", Provenance.REPORTED)
            })
        }

        val spec = SystemSpec(hostname, os.family, sections, nowMs)
        specCache = spec
        specAt = nowMs
        return spec
    }

    private fun volumeKey(mount: String): String {
        val clean = mount.trim().trimEnd('/').replace('\\', '/')
        if (clean.isEmpty() || clean == "/") return "root"
        return clean.substringAfterLast('/').ifBlank { "root" }.replace(Regex("[^A-Za-z0-9_@:-]"), "_")
    }
}
