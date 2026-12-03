package dev.pulse.platform

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.SpecSection
import dev.pulse.core.model.SpecValue
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Dependency-free Linux probe built on /proc, /sys and SMBIOS. Everything it reports is read
 * from the kernel; anything the kernel does not expose is simply absent, and the pipeline turns
 * that absence into an explicit "Unavailable" state with a reason. Nothing is estimated except
 * where [Provenance.ESTIMATED] is declared in the catalogue.
 */
class LinuxProbe : Probe {

    override val platform: String = "Linux"
    override val hostname: String = readText("/proc/sys/kernel/hostname").ifBlank { "localhost" }

    private val now0 = System.currentTimeMillis()
    private val bootTimeMs: Long
    private val clockTicks = 100.0       // USER_HZ; the value the kernel reports on all mainstream builds
    private val pageSize = 4096L

    private val cpuPrev = HashMap<String, LongArray>()
    private var lastCpuTimes: CpuTimes? = null
    private var lastCpuAt = 0L
    private var lastCtx: Pair<Double, Long>? = null
    private var lastRapl: Pair<Double, Long>? = null
    private var lastSwap: Pair<Double, Long>? = null
    private var lastPgfault: Pair<Double, Long>? = null
    private var lastThrottle: Pair<Double, Long>? = null
    private val processCpu = HashMap<String, Pair<Long, Long>>()   // identity -> (jiffies, atMs)
    private val procIo = HashMap<String, Triple<Double, Double, Long>>()
    private val procNet = HashMap<String, Pair<Long, Long>>()
    private val rate = dev.pulse.core.metrics.RateMeter(maxGapMs = 15_000, smoothing = 0.4)

    private var specCache: SystemSpec? = null
    private var specAt = 0L
    private val smartCache = HashMap<String, SmartInfo>()
    private var smartAt = 0L

    private val users: Map<Long, String> = runCatching {
        File("/etc/passwd").readLines().mapNotNull { line ->
            val p = line.split(':')
            if (p.size >= 3) (p[2].toLongOrNull() ?: return@mapNotNull null) to p[0] else null
        }.toMap()
    }.getOrDefault(emptyMap())

    init {
        bootTimeMs = (now0 - readFirstDouble("/proc/uptime") * 1000.0).toLong()
        // Prime CPU and counter deltas so the first published tick already has a real rate.
        primeCounters()
    }

    // ---------------------------------------------------------------- collect

    override fun collect(nowMs: Long): ProbeResult {
        val readings = ArrayList<Reading>(256)
        fun put(id: String, v: Double?) {
            if (v == null || !v.isFinite()) return
            readings += Reading.ok(id, v, nowMs)
        }

        val uptime = readFirstDouble("/proc/uptime")
        if (uptime > 0) put("sys.uptime.sec", uptime)
        if (bootTimeMs > 0) put("sys.boot.time", bootTimeMs.toDouble())
        // All three windows come from one file. A genuine 0.00 load on an idle machine is a
        // reading, not a missing source, so only an unreadable /proc/loadavg suppresses them.
        readLoadAvg()?.let { load ->
            put("sys.load.1m", load[0])
            put("sys.load.5m", load[1])
            put("sys.load.15m", load[2])
        }

        collectCpu(nowMs, ::put)
        collectMemory(nowMs, ::put)
        collectGpu(nowMs, ::put)
        collectStorage(nowMs, ::put)
        collectNetwork(nowMs, ::put)
        collectPower(nowMs, ::put)
        collectThermal(nowMs, ::put)

        val processes = collectProcesses(nowMs)
        put("sys.proc.count", processes.size.toDouble())
        put("sys.thread.count", processes.sumOf { it.threads }.toDouble())

        return ProbeResult(readings, processes)
    }

    private fun collectCpu(nowMs: Long, put: (String, Double?) -> Unit) {
        val stat = readText("/proc/stat")
        if (stat.isNotBlank()) {
            var cpu: CpuTimes? = null
            for (line in stat.lineSequence()) {
                if (line.startsWith("cpu ")) {
                    cpu = CpuTimes.parse(line) ?: continue
                } else if (line.startsWith("cpu")) {
                    val id = line.substring(3).substringBefore(' ')
                    val times = CpuTimes.parse(line) ?: continue
                    val key = "core$id"
                    val prev = cpuPrev[key]
                    val pct = times.busyPct(prev?.let { CpuTimes(it) })
                    if (pct != null) put("cpu.core.$id.pct", pct)
                    cpuPrev[key] = times.toLongArray()
                } else if (line.startsWith("ctxt ")) {
                    val counter = line.substringAfter(' ').trim().toLongOrNull() ?: continue
                    val prev = lastCtx
                    if (prev != null) {
                        val dt = (nowMs - prev.second) / 1000.0
                        if (dt > 0 && counter >= prev.first) put("cpu.ctxswitch.rate", (counter - prev.first) / dt)
                    }
                    lastCtx = counter.toDouble() to nowMs
                }
            }
            val aggregate = cpu
            if (aggregate != null) {
                val prev = lastCpuTimes
                val total = aggregate.busyPct(prev)
                if (total != null) {
                    put("cpu.total.pct", total)
                    put("cpu.user.pct", aggregate.userPct(prev))
                    put("cpu.system.pct", aggregate.systemPct(prev))
                    put("cpu.iowait.pct", aggregate.iowaitPct(prev))
                    put("cpu.irq.pct", aggregate.irqPct(prev))
                    put("cpu.steal.pct", aggregate.stealPct(prev))
                }
                lastCpuTimes = aggregate
                lastCpuAt = nowMs
            }
        }

        // Per-core frequency from cpufreq; fall back to /proc/cpuinfo when cpufreq is absent.
        val cpus = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) } ?: emptyArray()
        var freqSum = 0.0
        var freqCount = 0
        var maxFreq = 0.0
        for (dir in cpus.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: 0 }) {
            val id = dir.name.removePrefix("cpu")
            val cur = readDouble("${dir.path}/cpufreq/scaling_cur_freq") / 1000.0
            val max = readDouble("${dir.path}/cpufreq/cpuinfo_max_freq") / 1000.0
            if (max > maxFreq) maxFreq = max
            if (cur > 0) {
                put("cpu.core.$id.freq.mhz", cur)
                freqSum += cur
                freqCount++
            }
        }
        if (freqCount > 0) put("cpu.freq.avg.mhz", freqSum / freqCount)
        if (maxFreq > 0) put("cpu.freq.max.mhz", maxFreq)

        // Cache sizes.
        for (level in 1..3) {
            var total = 0.0
            for (dir in cpus) for (idx in 0..3) {
                val size = readText("${dir.path}/cache/index$idx/size")
                val lvl = readText("${dir.path}/cache/index$idx/level").toIntOrNull()
                if (lvl == level) total = max(total, parseSize(size))
            }
            put("cpu.cache.l${level}.bytes", total.takeIf { it > 0 })
        }

        // Package power via Intel RAPL (energy counter, microjoules, wraps at 2^32).
        val rapl = readDouble("/sys/class/powercap/intel-rapl:0/energy_uj")
        if (rapl > 0) {
            val prev = lastRapl
            if (prev != null) {
                val dt = (nowMs - prev.second) / 1000.0
                if (dt > 0) {
                    var delta = rapl - prev.first
                    if (delta < 0) delta += 4_294_967_296.0
                    put("cpu.power.w", delta / 1e6 / dt)
                }
            }
            lastRapl = rapl to nowMs
        }

        // Throttle counters exposed by the Intel/AMD thermal driver.
        val coreThrottle = readDouble("/sys/devices/system/cpu/cpu0/thermal_throttle/core_throttle_count")
        val pkgThrottle = readDouble("/sys/devices/system/cpu/cpu0/thermal_throttle/package_throttle_count")
        val throttle = if (pkgThrottle > 0) pkgThrottle else coreThrottle
        if (throttle > 0) {
            val prev = lastThrottle
            if (prev != null) {
                val dt = (nowMs - prev.second) / 1000.0
                val delta = (throttle - prev.first).coerceAtLeast(0.0)
                put("cpu.throttle.pct", if (dt > 0) (delta / (dt * 100.0) * 100.0).coerceIn(0.0, 100.0) else 0.0)
                put("thermal.throttle.active", if (delta > 0) 1.0 else 0.0)
            }
            lastThrottle = throttle to nowMs
        }

        // hwmon: package temperature, per-core temperature, voltage, fan.
        for (chip in hwmonChips()) {
            val name = chip.name.lowercase()
            for (i in 1..8) {
                val temp = chip.temp(i)
                val label = chip.tempLabel(i) ?: ""
                if (temp == null) continue
                when {
                    name.contains("coretemp") || name.contains("k10temp") || name.contains("zenpower") ||
                        name.contains("cpu") || name.contains("package") -> {
                        if (label.startsWith("Core", true)) {
                            val core = label.filter { it.isDigit() }.toIntOrNull()
                            if (core != null) put("cpu.temp.core.$core.c", temp)
                        } else if (label.contains("Package", true) || label.contains("Tctl", true) ||
                            label.contains("Tdie", true) || label.isBlank() || label.contains("Tccd", true)
                        ) {
                            put("cpu.temp.pkg.c", temp)
                        }
                    }
                    name.contains("nvme") -> {
                        val disk = nvmeDiskFor(chip)
                        if (disk != null) put("disk.$disk.temp.c", temp)
                    }
                    name.contains("amdgpu") -> put("gpu.0.temp.c", temp)
                    name.contains("iwlwifi") || name.contains("mt7921") -> Unit
                    name.contains("acpitz") -> put("thermal.zone.${chip.index}.c", temp)
                }
            }
            for (i in 0..2) {
                val fan = chip.fan(i) ?: continue
                put("thermal.fan.$i.rpm", fan)
                val pwm = chip.pwm(i)
                if (pwm != null) put("thermal.fan.$i.pct", pwm / 255.0 * 100.0)
            }
            if (name.contains("k10temp") || name.contains("coretemp")) {
                val volts = chip.`in`(0)
                if (volts != null) put("cpu.volt.v", volts)
            }
        }

        // Thermal zones not covered by hwmon (ACPI).
        for (zone in thermalZones()) {
            put("thermal.zone.${zone.index}.c", zone.celsius)
        }
    }

    private fun collectMemory(nowMs: Long, put: (String, Double?) -> Unit) {
        val info = MemInfo.read()
        if (info.total <= 0) return
        put("mem.total.bytes", info.total)
        put("mem.available.bytes", info.available)
        put("mem.used.bytes", (info.total - info.available).coerceAtLeast(0.0))
        put("mem.free.bytes", info.free)
        put("mem.cached.bytes", info.cached)
        put("mem.buffers.bytes", info.buffers)
        put("mem.cached.ratio", info.cached / info.total * 100.0)
        put("mem.swap.total.bytes", info.swapTotal)
        put("mem.swap.used.bytes", (info.swapTotal - info.swapFree).coerceAtLeast(0.0))
        info.compressed?.let { put("mem.compressed.bytes", it) }

        val stat = readText("/proc/vmstat")
        if (stat.isNotBlank()) {
            var pswpin = 0.0
            var pswpout = 0.0
            var pgfault = 0.0
            var pgmajfault = 0.0
            for (line in stat.lineSequence()) {
                val parts = line.split(' ')
                if (parts.size < 2) continue
                val v = parts[1].toDoubleOrNull() ?: continue
                when (parts[0]) {
                    "pswpin" -> pswpin = v
                    "pswpout" -> pswpout = v
                    "pgfault" -> pgfault = v
                    "pgmajfault" -> pgmajfault = v
                }
            }
            val swap = pswpin + pswpout
            val prev = lastSwap
            if (prev != null) {
                val dt = (nowMs - prev.second) / 1000.0
                if (dt > 0 && swap >= prev.first) put("mem.swap.rate", (swap - prev.first) * pageSize / dt)
            }
            lastSwap = swap to nowMs

            val faults = pgfault + pgmajfault
            val prevFault = lastPgfault
            if (prevFault != null) {
                val dt = (nowMs - prevFault.second) / 1000.0
                if (dt > 0 && faults >= prevFault.first) put("mem.pagefault.rate", (faults - prevFault.first) / dt)
            }
            lastPgfault = faults to nowMs
        }

        val psi = readText("/proc/pressure/memory")
        val avg10 = Regex("some avg10=([0-9.]+)").find(psi)?.groupValues?.get(1)?.toDoubleOrNull()
        if (avg10 != null) put("mem.pressure.pct", avg10)
    }

    private fun collectGpu(nowMs: Long, put: (String, Double?) -> Unit) {
        // NVIDIA is only visible through its management interface.
        val nvidia = Nvidia.query()
        if (nvidia != null) {
            put("gpu.0.util.pct", nvidia.util)
            put("gpu.0.mem.total.bytes", nvidia.memTotal)
            put("gpu.0.mem.used.bytes", nvidia.memUsed)
            put("gpu.0.temp.c", nvidia.temp)
            put("gpu.0.power.w", nvidia.power)
            put("gpu.0.clock.core.mhz", nvidia.coreClock)
            put("gpu.0.clock.mem.mhz", nvidia.memClock)
            put("gpu.0.fan.pct", nvidia.fan)
        }

        val cards = File("/sys/class/drm").listFiles { f -> f.name.matches(Regex("card\\d+")) } ?: emptyArray()
        for (card in cards.sortedBy { it.name }) {
            val device = File(card, "device")
            val id = card.name.removePrefix("card").toIntOrNull() ?: 0
            val vendor = readText("${device.path}/vendor")
            val busy = readDouble("${device.path}/gpu_busy_percent")
            if (busy > 0) put("gpu.$id.util.pct", busy)
            val vramTotal = readDouble("${device.path}/mem_info_vram_total")
            val vramUsed = readDouble("${device.path}/mem_info_vram_used")
            val vramVis = readDouble("${device.path}/mem_info_vis_vram_total")
            if (vramTotal > 0) put("gpu.$id.mem.total.bytes", vramTotal)
            if (vramUsed > 0) put("gpu.$id.mem.used.bytes", vramUsed)
            if (vramVis > 0 && vramTotal == 0.0) put("gpu.$id.mem.total.bytes", vramVis)
            if (vramTotal > 0) put("gpu.$id.mem.shared.bytes", 0.0)

            val hwmon = File(device, "hwmon")
            for (chip in hwmon.listFiles() ?: emptyArray()) {
                for (i in 1..3) {
                    val t = readDouble("${chip.path}/temp${i}_input") / 1000.0
                    if (t <= 0) continue
                    if (i == 1) put("gpu.$id.temp.c", t) else put("gpu.$id.temp.mem.c", t)
                }
                val power = readDouble("${chip.path}/power1_average")
                if (power > 0) put("gpu.$id.power.w", power / 1e6)
                val fan = readDouble("${chip.path}/fan1_input")
                if (fan > 0) put("gpu.$id.fan.pct", (fan / 4000.0 * 100.0).coerceIn(0.0, 100.0))
            }

            val sclk = readText("${device.path}/pp_dpm_sclk")
            val mclk = readText("${device.path}/pp_dpm_mclk")
            parseDpm(sclk)?.let { put("gpu.$id.clock.core.mhz", it) }
            parseDpm(mclk)?.let { put("gpu.$id.clock.mem.mhz", it) }
            val pcie = readText("${device.path}/current_link_speed")
            if (pcie.isNotBlank()) {
                val gen = Regex("([0-9.]+) GT/s").find(pcie)?.groupValues?.get(1)?.toDoubleOrNull()
                if (gen != null) put("gpu.$id.pcie.gen", gen)
            }
            val width = readDouble("${device.path}/current_link_width")
            if (width > 0) put("gpu.$id.pcie.width", width)

            if (vendor == "0x8086") {
                val gt = File(device, "gt/gt0")
                val cur = readDouble("${gt.path}/rps_cur_freq_mhz")
                if (cur > 0) put("gpu.$id.clock.core.mhz", cur)
            }
        }
    }

    private fun collectStorage(nowMs: Long, put: (String, Double?) -> Unit) {
        val blocks = File("/sys/block").listFiles() ?: emptyArray()
        val smart = smartInfo()
        for (block in blocks.sortedBy { it.name }) {
            val name = block.name
            if (name.startsWith("loop") || name.startsWith("ram") || name.startsWith("zram") ||
                name.startsWith("dm-") || name.startsWith("md") || name.startsWith("sr")
            ) continue
            // Only physical devices (or virtio/mmc) have a device symlink.
            if (!File(block, "device").exists()) continue
            val stat = readText("${block.path}/stat").trim().split(Regex("\\s+"))
            if (stat.size < 11) continue
            val reads = stat[0].toDoubleOrNull() ?: 0.0
            val sectorsRead = stat[2].toDoubleOrNull() ?: 0.0
            val writes = stat[4].toDoubleOrNull() ?: 0.0
            val sectorsWritten = stat[6].toDoubleOrNull() ?: 0.0
            val ioMs = stat[9].toDoubleOrNull() ?: 0.0
            val inFlight = stat[8].toDoubleOrNull() ?: 0.0
            val readRate = rate.update("disk.$name.read", sectorsRead * 512.0, nowMs)
            val writeRate = rate.update("disk.$name.write", sectorsWritten * 512.0, nowMs)
            val readIops = rate.update("disk.$name.riops", reads, nowMs)
            val writeIops = rate.update("disk.$name.wiops", writes, nowMs)
            if (readRate != null) put("disk.$name.read.rate", readRate)
            if (writeRate != null) put("disk.$name.write.rate", writeRate)
            if (readIops != null) put("disk.$name.read.iops", readIops)
            if (writeIops != null) put("disk.$name.write.iops", writeIops)
            val busy = rate.update("disk.$name.busy", ioMs, nowMs)
            busy?.let { put("disk.$name.busy.pct", (it * 0.1).coerceIn(0.0, 100.0)) }
            put("disk.$name.queue.depth", inFlight)
            if (ioMs > 0 && (reads + writes) > 0) put("disk.$name.latency.ms", ioMs / (reads + writes))

            smart[name]?.let { s ->
                put("disk.$name.smart.health", s.health)
                s.powerOnHours?.let { put("disk.$name.smart.poh", it) }
                s.reallocated?.let { put("disk.$name.smart.reallocated", it) }
                s.wearPct?.let { put("disk.$name.smart.wear.pct", it) }
                s.totalWritten?.let { put("disk.$name.smart.tbw.bytes", it) }
                s.tempC?.let { put("disk.$name.temp.c", it) }
            }
        }

        for (fs in volumeStores()) {
            put("vol.${fs.key}.used.bytes", fs.used)
            put("vol.${fs.key}.free.bytes", fs.free)
            put("vol.${fs.key}.used.pct", fs.usedPct)
        }
    }

    private fun collectNetwork(nowMs: Long, put: (String, Double?) -> Unit) {
        val dir = File("/sys/class/net")
        for (iface in dir.listFiles()?.sortedBy { it.name } ?: emptyList()) {
            val name = iface.name
            if (!includeInterface(name)) continue
            val rxBytes = readDouble("${iface.path}/statistics/rx_bytes")
            val txBytes = readDouble("${iface.path}/statistics/tx_bytes")
            val rxPackets = readDouble("${iface.path}/statistics/rx_packets")
            val txPackets = readDouble("${iface.path}/statistics/tx_packets")
            val rxErrors = readDouble("${iface.path}/statistics/rx_errors")
            val rxDropped = readDouble("${iface.path}/statistics/rx_dropped")
            val rx = rate.update("net.$name.rx", rxBytes, nowMs)
            val tx = rate.update("net.$name.tx", txBytes, nowMs)
            val rp = rate.update("net.$name.rp", rxPackets, nowMs)
            val tp = rate.update("net.$name.tp", txPackets, nowMs)
            val re = rate.update("net.$name.re", rxErrors, nowMs)
            val rd = rate.update("net.$name.rd", rxDropped, nowMs)
            rx?.let { put("net.$name.rx.rate", it) }
            tx?.let { put("net.$name.tx.rate", it) }
            rp?.let { put("net.$name.rx.packets", it.coerceAtLeast(0.0)) }
            tp?.let { put("net.$name.tx.packets", it.coerceAtLeast(0.0)) }
            re?.let { put("net.$name.rx.errors", it.coerceAtLeast(0.0)) }
            rd?.let { put("net.$name.rx.dropped", it.coerceAtLeast(0.0)) }
            val speedMbit = readDouble("${iface.path}/speed")
            val speed = if (speedMbit > 0 && speedMbit < 1e7) speedMbit * 1e6 else 0.0
            if (speed > 0) {
                put("net.$name.link.speed", speed)
                if (rx != null && tx != null) put("net.$name.util.pct", ((rx + tx) * 8 / speed * 100).coerceIn(0.0, 100.0))
            }
        }

        val wireless = readText("/proc/net/wireless")
        for (line in wireless.lineSequence()) {
            if (!line.contains(':')) continue
            val name = line.substringBefore(':').trim()
            if (!includeInterface(name)) continue
            val parts = line.substringAfter(':').trim().split(Regex("\\s+"))
            val level = parts.getOrNull(2)?.trimEnd('.')?.toDoubleOrNull()
            if (level != null && level < 0) put("net.wifi.rssi.dbm", level)
        }

        var connections = 0L
        for (file in listOf("/proc/net/tcp", "/proc/net/tcp6", "/proc/net/udp", "/proc/net/udp6")) {
            val lines = runCatching { File(file).readLines() }.getOrNull() ?: continue
            connections += (lines.size - 1).coerceAtLeast(0)
        }
        if (connections > 0) put("net.connections.count", connections.toDouble())
    }

    private fun collectPower(nowMs: Long, put: (String, Double?) -> Unit) {
        var acOnline: Boolean? = null
        val supplies = File("/sys/class/power_supply").listFiles() ?: emptyArray()
        for (s in supplies) {
            val type = readText("${s.path}/type")
            when (type) {
                "Mains", "AC", "USB" -> {
                    val online = readDouble("${s.path}/online")
                    if (online >= 0) acOnline = (online >= 1) || acOnline == true
                }
                "Battery" -> {
                    val capacity = readDouble("${s.path}/capacity")
                    if (capacity in 0.0..100.0) put("power.battery.pct", capacity)
                    val status = readText("${s.path}/status")
                    val state = when (status.lowercase()) {
                        "charging" -> 1.0
                        "discharging" -> 2.0
                        "full" -> 3.0
                        "not charging" -> 4.0
                        else -> 0.0
                    }
                    put("power.battery.state", state)
                    val powerUw = readDouble("${s.path}/power_now")
                    val currentUa = readDouble("${s.path}/current_now")
                    val voltageUv = readDouble("${s.path}/voltage_now")
                    val watts = when {
                        powerUw > 0 -> powerUw / 1e6
                        currentUa != 0.0 && voltageUv > 0 -> abs(currentUa * voltageUv) / 1e12
                        else -> 0.0
                    }
                    if (watts > 0) put("power.battery.rate.w", if (status.equals("discharging", true)) watts else -watts)
                    val cycles = readDouble("${s.path}/cycle_count")
                    if (cycles > 0) put("power.battery.cycles", cycles)
                    val temp = readDouble("${s.path}/temp") / 10.0
                    if (temp > 0) put("power.battery.temp.c", temp)
                    val energyNow = readDouble("${s.path}/energy_now")
                    val energyFull = readDouble("${s.path}/energy_full")
                    if (energyFull > 0) put("power.battery.health.pct", energyNow / energyFull * 100.0)
                }
            }
        }
        acOnline?.let { put("power.ac.online", if (it) 1.0 else 0.0) }
        if (acOnline != true) {
            val power = readDouble("/sys/class/powercap/intel-rapl:0/energy_uj")
            if (power <= 0) put("power.system.w", null)
        }
    }

    private fun collectThermal(nowMs: Long, put: (String, Double?) -> Unit) {
        for (zone in thermalZones()) put("thermal.zone.${zone.index}.c", zone.celsius)
    }

    // ---------------------------------------------------------------- processes

    private fun collectProcesses(nowMs: Long): List<ProcessSample> {
        val out = ArrayList<ProcessSample>(256)
        val dir = File("/proc")
        val elapsed = 1.0
        for (entry in dir.listFiles() ?: emptyArray()) {
            val pid = entry.name.toLongOrNull() ?: continue
            if (pid <= 0) continue
            val statText = runCatching { File(entry, "stat").readText() }.getOrNull() ?: continue
            val close = statText.lastIndexOf(')')
            if (close < 0) continue
            val comm = statText.substringAfter('(').substringBeforeLast(')')
            val fields = statText.substring(close + 2).trim().split(Regex("\\s+"))
            if (fields.size < 22) continue
            fun f(i: Int) = fields.getOrNull(i)?.toLongOrNull() ?: 0L

            val state = when (fields[0]) {
                "R" -> ProcessState.RUNNING
                "S", "D", "I" -> ProcessState.SLEEPING
                "T", "t" -> ProcessState.STOPPED
                "Z" -> ProcessState.ZOMBIE
                "X", "x" -> ProcessState.IDLE
                else -> ProcessState.UNKNOWN
            }
            val ppid = f(1)
            val utime = f(11)
            val stime = f(12)
            val threads = f(17).toInt().coerceAtLeast(1)
            val startTicks = f(19)
            val rssPages = f(21)
            val startTimeMs = bootTimeMs + (startTicks * 1000.0 / clockTicks).toLong()

            // Fields after the comm: 0 state, 1 ppid, ..., 11 utime, 12 stime, 13 cutime,
            // 14 cstime, 15 priority, 16 nice, 17 num_threads, 18 itrealvalue,
            // 19 starttime, 20 vsize, 21 rss.
            val virtualBytes = (fields.getOrNull(20)?.toLongOrNull() ?: 0L)
            val identity = "$pid@$startTimeMs"
            val prev = processCpu[identity]
            val ticks = utime + stime
            val cpuPct = if (prev != null) {
                val dtMs = (nowMs - prev.second).coerceAtLeast(1)
                val delta = (ticks - prev.first).coerceAtLeast(0)
                (delta / clockTicks) * 100_000.0 / dtMs
            } else 0.0
            processCpu[identity] = ticks to nowMs

            val rss = (rssPages * pageSize).coerceAtLeast(0)
            val name = comm.ifBlank { "pid $pid" }
            val io = runCatching { File(entry, "io").readLines() }.getOrNull()
            var readBytes = 0.0
            var writeBytes = 0.0
            if (io != null) {
                for (line in io) {
                    val key = line.substringBefore(':')
                    val v = line.substringAfter(':').trim().toDoubleOrNull() ?: continue
                    when (key) {
                        "read_bytes" -> readBytes = v
                        "write_bytes" -> writeBytes = v
                    }
                }
            }
            val ioPrev = procIo[identity]
            val readRate = if (ioPrev != null) {
                val dt = (nowMs - ioPrev.third).coerceAtLeast(1) / 1000.0
                (readBytes - ioPrev.first).coerceAtLeast(0.0) / dt
            } else 0.0
            val writeRate = if (ioPrev != null) {
                val dt = (nowMs - ioPrev.third).coerceAtLeast(1) / 1000.0
                (writeBytes - ioPrev.second).coerceAtLeast(0.0) / dt
            } else 0.0
            procIo[identity] = Triple(readBytes, writeBytes, nowMs)

            val cmdline = runCatching {
                File(entry, "cmdline").readBytes().toString(Charsets.UTF_8).trimEnd('\u0000').replace('\u0000', ' ')
            }.getOrDefault("").take(512)
            val exe = runCatching { Files.readSymbolicLink(Paths.get("/proc/$pid/exe")).toString() }.getOrNull()
            val uid = runCatching {
                File(entry, "status").readLines().firstOrNull { it.startsWith("Uid:") }
                    ?.substringAfter("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toLongOrNull()
            }.getOrNull()

            out += ProcessSample(
                pid = pid,
                ppid = ppid,
                name = name,
                exePath = exe,
                cmdline = cmdline.ifBlank { null },
                user = uid?.let { users[it] } ?: uid?.toString(),
                state = state,
                cpuPct = cpuPct.coerceIn(0.0, 100.0 * 4096),
                rssBytes = rss,
                privateBytes = 0,
                virtualBytes = virtualBytes,
                threads = threads,
                startTimeMs = startTimeMs,
                readBytesPerSec = readRate,
                writeBytesPerSec = writeRate
            )
        }
        // Forget dead identities so the map cannot grow without bound over days.
        if (processCpu.size > 4096) {
            val alive = out.map { it.identity }.toHashSet()
            processCpu.keys.retainAll(alive)
            procIo.keys.retainAll(alive)
        }
        return out.sortedByDescending { it.cpuPct }
    }

    // ---------------------------------------------------------------- spec

    override fun spec(nowMs: Long): SystemSpec? {
        val cached = specCache
        if (cached != null && nowMs - specAt < 5 * 60_000) return cached
        val smbios = Smbios.read()
        val sections = ArrayList<SpecSection>()
        val osRelease = parseOsRelease()
        val cpuInfo = parseCpuInfo()
        val mem = MemInfo.read()

        sections += SpecSection("System", listOfNotNull(
            SpecValue("Hostname", hostname),
            SpecValue("Operating system", osRelease),
            SpecValue("Kernel", readText("/proc/sys/kernel/osrelease")),
            SpecValue("Architecture", System.getProperty("os.arch") ?: "—"),
            SpecValue("Machine", smbios.system?.let { listOfNotNull(it.manufacturer, it.product).joinToString(" ").trim() }
                ?: "—"),
            SpecValue("Firmware", smbios.bios?.let { listOfNotNull(it.vendor, it.version).joinToString(" ").trim() }
                ?: "—", Provenance.REPORTED),
            SpecValue("Uptime", formatUptime(readFirstDouble("/proc/uptime"))),
            SpecValue("Time zone", java.util.TimeZone.getDefault().id)
        ))

        sections += SpecSection("Processor", listOfNotNull(
            SpecValue("Model", cpuInfo.model),
            SpecValue("Physical / logical cores", "${cpuInfo.physicalCores} / ${Runtime.getRuntime().availableProcessors()}"),
            SpecValue("Base / boost", listOfNotNull(
                smbios.processor?.maxSpeedMhz?.let { "%.2f GHz max".format(it / 1000.0) },
                cpuInfo.maxMhz.takeIf { it > 0 }?.let { "%.2f GHz".format(it / 1000.0) }
            ).joinToString(" · ").ifBlank { "—" }),
            SpecValue("Socket", smbios.processor?.socket ?: "—"),
            SpecValue("L1 / L2 / L3", cpuCacheSummary()),
            SpecValue("Virtualization", if (smbios.processor?.virtualization == true) "Enabled" else "Not exposed",
                Provenance.REPORTED)
        ))

        val modules = smbios.memoryDevices
        sections += SpecSection("Memory", buildList {
            add(SpecValue("Installed", "${dev.pulse.core.model.Format.bytesIec(mem.total)} · ${modules.size} module(s)"))
            val speed = modules.mapNotNull { it.configuredSpeed ?: it.speed }.maxOrNull()
            if (speed != null) add(SpecValue("Configured speed", "$speed MT/s"))
            if (modules.isNotEmpty()) {
                add(SpecValue("Modules", modules.joinToString(" · ") { m ->
                    "${m.sizeGb} GB ${m.manufacturer ?: ""} ${m.partNumber ?: ""} (${m.locator ?: "?"})".trim()
                }))
                add(SpecValue("Serial numbers", "…hidden by default…", Provenance.MEASURED, sensitive = true))
            }
            add(SpecValue("Swap", "${dev.pulse.core.model.Format.bytesIec(mem.swapTotal)} total"))
        })

        val gpuLines = gpuDescriptions()
        if (gpuLines.isNotEmpty()) sections += SpecSection("Graphics", gpuLines)

        val diskRows = ArrayList<SpecValue>()
        for (block in File("/sys/block").listFiles()?.sortedBy { it.name } ?: emptyList()) {
            if (!File(block, "device").exists()) continue
            val name = block.name
            val sizeSectors = readDouble("${block.path}/size")
            val model = readText("${block.path}/device/model").ifBlank { readText("${block.path}/device/name") }
            val vendor = readText("${block.path}/device/vendor")
            val rotational = readDouble("${block.path}/queue/rotational") >= 1
            diskRows += SpecValue(
                "Disk ${diskRows.size}",
                "$name · ${dev.pulse.core.model.Format.bytesIec(sizeSectors * 512)} · ${if (rotational) "HDD" else "SSD/NVMe"} · ${listOf(vendor, model).joinToString(" ").trim()}"
            )
        }
        if (diskRows.isNotEmpty()) {
            diskRows += SpecValue("SMART", smartSummary(), Provenance.REPORTED)
            sections += SpecSection("Storage", diskRows)
        }

        val netRows = ArrayList<SpecValue>()
        for (iface in File("/sys/class/net").listFiles()?.sortedBy { it.name } ?: emptyList()) {
            if (!includeInterface(iface.name)) continue
            val speed = readDouble("${iface.path}/speed")
            val mac = readText("${iface.path}/address")
            val wireless = File(iface, "wireless").exists()
            netRows += SpecValue(
                iface.name,
                "${if (wireless) "Wireless" else "Wired"} · ${if (speed > 0) "${speed.toLong()} Mbit/s" else "link speed unknown"} · ${Format.maskMac(mac)}",
                Provenance.REPORTED
            )
        }
        if (netRows.isNotEmpty()) sections += SpecSection("Network", netRows)

        val powerRows = ArrayList<SpecValue>()
        for (s in File("/sys/class/power_supply").listFiles() ?: emptyArray()) {
            val type = readText("${s.path}/type")
            if (type == "Battery") {
                val design = readDouble("${s.path}/energy_full_design")
                val full = readDouble("${s.path}/energy_full")
                val health = if (design > 0 && full > 0) full / design * 100 else null
                powerRows += SpecValue("Battery", buildString {
                    append(readText("${s.path}/manufacturer").ifBlank { "Battery" })
                    append(" · ")
                    append(dev.pulse.core.model.Format.bytesIec(full))
                    if (health != null) append(" · ${"%.0f".format(health)} % health")
                })
                val cycles = readDouble("${s.path}/cycle_count")
                if (cycles > 0) powerRows += SpecValue("Cycles", "${cycles.toLong()}")
                powerRows += SpecValue("Chemistry", readText("${s.path}/technology").ifBlank { "—" })
            }
        }
        if (powerRows.isNotEmpty()) sections += SpecSection("Power", powerRows)

        val security = ArrayList<SpecValue>()
        val secureBoot = readText("/sys/firmware/efi/efivars/SecureBoot-8be4df61-93ca-11d2-aa0d-00e098032b8c")
        if (secureBoot.isNotBlank()) {
            security += SpecValue("Secure Boot", if (secureBoot.last().code == 1) "Enabled" else "Disabled", Provenance.REPORTED)
        }
        val encryption = runCatching {
            File("/proc/mounts").readLines().firstOrNull { it.split(' ').getOrNull(1) == "/" }
                ?.split(' ')?.getOrNull(0)
        }.getOrNull()
        if (encryption != null) {
            security += SpecValue("Root device", encryption, Provenance.REPORTED)
            security += SpecValue("Disk encryption", if (encryption.contains("mapper")) "LUKS (mapped)" else "Not detected",
                Provenance.REPORTED)
        }
        if (security.isNotEmpty()) sections += SpecSection("Security", security)

        val spec = SystemSpec(hostname, osRelease, sections, nowMs)
        specCache = spec
        specAt = nowMs
        return spec
    }

    // ---------------------------------------------------------------- helpers

    private fun primeCounters() {
        val stat = readText("/proc/stat")
        for (line in stat.lineSequence()) {
            if (line.startsWith("cpu ")) lastCpuTimes = CpuTimes.parse(line)
            else if (line.startsWith("cpu")) {
                val id = line.substring(3).substringBefore(' ')
                CpuTimes.parse(line)?.let { cpuPrev["core$id"] = it.toLongArray() }
            } else if (line.startsWith("ctxt ")) {
                lastCtx = (line.substringAfter(' ').trim().toLongOrNull()?.toDouble() ?: 0.0) to now0
            }
        }
        lastSwap = (readVm("pswpin") + readVm("pswpout")) to now0
        lastPgfault = (readVm("pgfault") + readVm("pgmajfault")) to now0
        lastThrottle = readDouble("/sys/devices/system/cpu/cpu0/thermal_throttle/package_throttle_count") to now0
        lastRapl = readDouble("/sys/class/powercap/intel-rapl:0/energy_uj") to now0
    }

    private fun readVm(key: String): Double {
        val text = readText("/proc/vmstat")
        for (line in text.lineSequence()) {
            if (line.startsWith("$key ")) return line.substringAfter(' ').toDoubleOrNull() ?: 0.0
        }
        return 0.0
    }

    private fun includeInterface(name: String): Boolean {
        if (name == "lo") return false
        if (name.startsWith("veth") || name.startsWith("docker") || name.startsWith("br-") ||
            name.startsWith("virbr") || name.startsWith("tun") || name.startsWith("tap") ||
            name.startsWith("cni") || name.startsWith("flannel") || name.startsWith("kube")
        ) return false
        return File("/sys/class/net/$name/device").exists() || File("/sys/class/net/$name/wireless").exists() ||
            name.startsWith("wl") || name.startsWith("en") || name.startsWith("eth") || name.startsWith("ww")
    }

    private fun hwmonChips(): List<Hwmon> =
        (File("/sys/class/hwmon").listFiles() ?: emptyArray()).sortedBy { it.name }.mapNotNull { dir ->
            val name = readText("${dir.path}/name")
            if (name.isBlank()) null else Hwmon(
                dir, name, dir.name.removePrefix("hwmon").toIntOrNull() ?: 0,
                tempReader = { i -> readDouble("${dir.path}/temp${i}_input") / 1000.0 },
                labelReader = { i -> readText("${dir.path}/temp${i}_label") },
                fanReader = { i -> readDouble("${dir.path}/fan${i}_input") },
                pwmReader = { i -> readDouble("${dir.path}/pwm${i}") },
                inReader = { i -> readDouble("${dir.path}/in${i}_input") / 1000.0 }
            )
        }

    private fun nvmeDiskFor(chip: Hwmon): String? {
        return runCatching {
            val target = Files.readSymbolicLink(chip.dir.toPath().resolve("device")).fileName.toString()
            File("/sys/block").listFiles()?.firstOrNull { it.name.startsWith("nvme") && it.name.contains(target.removePrefix("nvme")) }?.name
                ?: File("/sys/block").listFiles()?.firstOrNull { it.name.startsWith("nvme") }?.name
        }.getOrNull()
    }

    private fun thermalZones(): List<ThermalZone> =
        (File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray())
            .sortedBy { it.name }
            .mapNotNull { dir ->
                val celsius = readDouble("${dir.path}/temp") / 1000.0
                if (celsius <= 0) null else ThermalZone(dir.name.removePrefix("thermal_zone").toIntOrNull() ?: 0, celsius)
            }

    private fun volumeStores(): List<VolumeInfo> {
        val out = ArrayList<VolumeInfo>()
        val seen = HashSet<String>()
        for (store in java.nio.file.FileSystems.getDefault().fileStores) {
            val total = runCatching { store.totalSpace }.getOrDefault(0L)
            val free = runCatching { store.usableSpace }.getOrDefault(0L)
            if (total <= 0) continue
            val type = runCatching { store.type() }.getOrDefault("")
            if (type in setOf("proc", "sysfs", "tmpfs", "devtmpfs", "cgroup", "cgroup2", "squashfs", "overlay", "ramfs", "devpts", "securityfs", "debugfs", "tracefs", "configfs", "pstore", "bpf", "autofs", "mqueue", "hugetlbfs", "fusectl", "binfmt_misc", "efivarfs", "nsfs")) continue
            val mount = runCatching { store.name() }.getOrDefault("")
            val key = volumeKey(mount)
            if (!seen.add(key)) continue
            out += VolumeInfo(key, (total - free).toDouble(), free.toDouble(), (total - free) * 100.0 / total)
        }
        return out
    }

    private fun volumeKey(mount: String): String {
        val clean = mount.trim().trimEnd('/')
        if (clean.isEmpty() || clean == "/") return "root"
        val base = clean.substringAfterLast('/').ifBlank { "root" }
        return base.replace(Regex("[^A-Za-z0-9_@:-]"), "_")
    }

    private fun gpuDescriptions(): List<SpecValue> {
        val rows = ArrayList<SpecValue>()
        val nv = Nvidia.describe()
        if (nv != null) {
            rows += SpecValue("GPU 0", nv)
        }
        for (card in File("/sys/class/drm").listFiles { f -> f.name.matches(Regex("card\\d+")) }?.sortedBy { it.name } ?: emptyList()) {
            val device = File(card, "device")
            val name = readText("${device.path}/product_name").ifBlank {
                readText("${device.path}/device").let { id ->
                    when (readText("${device.path}/vendor")) {
                        "0x10de" -> "NVIDIA GPU (proprietary driver)"
                        "0x1002" -> "AMD Radeon graphics"
                        "0x8086" -> "Intel graphics"
                        else -> "GPU $id"
                    }
                }
            }
            val vram = readDouble("${device.path}/mem_info_vram_total")
            rows += SpecValue("GPU ${rows.size}", buildString {
                append(name)
                if (vram > 0) append(" · ${dev.pulse.core.model.Format.bytesIec(vram)} VRAM")
                val driver = runCatching { Files.readSymbolicLink(Paths.get("${device.path}/driver")).fileName.toString() }.getOrNull()
                if (driver != null) append(" · $driver")
            })
        }
        return rows
    }

    private fun smartInfo(): Map<String, SmartInfo> {
        val now = System.currentTimeMillis()
        if (now - smartAt < 60_000) return smartCache
        smartAt = now
        smartCache.clear()
        // nvme-cli, when present, is the only reliable source for wear and power-on hours.
        for (block in File("/sys/block").listFiles() ?: emptyArray()) {
            if (!block.name.startsWith("nvme")) continue
            val dev = "/dev/${block.name}"
            if (!File(dev).exists()) continue
            val json = runCatching { Shell.run(listOf("nvme", "smart-log", dev, "-o", "json"), 4_000) }.getOrNull() ?: continue
            val health = when {
                "\"critical_warning\" : 0" in json || "\"critical_warning\":0" in json -> 0.0
                else -> 1.0
            }
            val poh = Regex("\"power_on_hours\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            val wear = Regex("\"percentage_used\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            val written = Regex("\"data_units_written\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            val temp = Regex("\"temperature\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toDoubleOrNull()
            smartCache[block.name] = SmartInfo(health, poh, 0.0, wear, written?.let { it * 512_000.0 }, temp?.toDouble())
        }
        return smartCache
    }

    private fun smartSummary(): String {
        val info = smartInfo()
        if (info.isEmpty()) return "Not available without nvme-cli or an elevated helper"
        return info.entries.joinToString(" · ") { (disk, s) ->
            "$disk ${if (s.health == 0.0) "OK" else "WARNING"}" +
                (s.powerOnHours?.let { ", ${it.toLong()} h" } ?: "") +
                (s.wearPct?.let { ", ${it.toLong()} % worn" } ?: "")
        }
    }

    private fun cpuCacheSummary(): String {
        val cpus = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) } ?: return "—"
        val best = HashMap<Int, Double>()
        for (dir in cpus) for (i in 0..3) {
            val lvl = readText("${dir.path}/cache/index$i/level").toIntOrNull() ?: continue
            val size = parseSize(readText("${dir.path}/cache/index$i/size"))
            if (size > (best[lvl] ?: 0.0)) best[lvl] = size
        }
        if (best.isEmpty()) return "—"
        return (1..3).mapNotNull { lvl -> best[lvl]?.let { "L$lvl ${dev.pulse.core.model.Format.bytesIec(it)}" } }.joinToString(" / ")
    }

    private fun parseCpuInfo(): CpuInfo {
        val text = readText("/proc/cpuinfo")
        var model = ""
        var maxMhz = 0.0
        var physical = 0
        var cores = 0
        for (line in text.lineSequence()) {
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            when (key) {
                "model name" -> if (model.isBlank()) model = value
                "cpu MHz" -> value.toDoubleOrNull()?.let { if (it > maxMhz) maxMhz = it }
                "physical id" -> physical = max(physical, (value.toIntOrNull() ?: 0) + 1)
                "cpu cores" -> cores = max(cores, value.toIntOrNull() ?: 0)
            }
        }
        val physicalCores = when {
            physical > 0 && cores > 0 -> physical * cores
            cores > 0 -> cores
            else -> Runtime.getRuntime().availableProcessors()
        }
        return CpuInfo(model.ifBlank { "Unknown processor" }, physicalCores, maxMhz)
    }

    private fun parseOsRelease(): String {
        val text = readText("/etc/os-release")
        val pretty = Regex("PRETTY_NAME=\"?([^\"\\n]+)\"?").find(text)?.groupValues?.get(1)
        return pretty ?: "Linux"
    }

    private fun formatUptime(sec: Double): String {
        val total = sec.toLong()
        val d = total / 86_400
        val h = (total % 86_400) / 3600
        val m = (total % 3600) / 60
        return when {
            d > 0 -> "$d d $h h"
            h > 0 -> "$h h $m min"
            else -> "$m min"
        }
    }

    private fun parseDpm(text: String): Double? {
        // amdgpu: "0: 500Mhz\n1: 2100Mhz *" — the starred line is the active level.
        val active = text.lineSequence().firstOrNull { it.contains('*') } ?: return null
        return Regex("([0-9.]+)\\s*Mhz", RegexOption.IGNORE_CASE).find(active)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    private fun parseSize(text: String): Double {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return 0.0
        val num = Regex("([0-9.]+)").find(t)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 0.0
        return when {
            t.endsWith("kb") || t.endsWith("k") -> num * 1024
            t.endsWith("mb") || t.endsWith("m") -> num * 1024 * 1024
            t.endsWith("gb") || t.endsWith("g") -> num * 1024 * 1024 * 1024
            else -> num
        }
    }

    private class Hwmon(
        val dir: File,
        val name: String,
        val index: Int,
        private val tempReader: (Int) -> Double,
        private val labelReader: (Int) -> String,
        private val fanReader: (Int) -> Double,
        private val pwmReader: (Int) -> Double,
        private val inReader: (Int) -> Double
    ) {
        fun temp(i: Int): Double? = tempReader(i).takeIf { it != 0.0 && it.isFinite() }
        fun tempLabel(i: Int): String? = labelReader(i).ifBlank { null }
        fun fan(i: Int): Double? = fanReader(i).takeIf { it > 0 }
        fun pwm(i: Int): Double? = pwmReader(i).takeIf { it > 0 }
        fun `in`(i: Int): Double? = inReader(i).takeIf { it > 0 }
    }

    private data class ThermalZone(val index: Int, val celsius: Double)
    private data class VolumeInfo(val key: String, val used: Double, val free: Double, val usedPct: Double)
    private data class CpuInfo(val model: String, val physicalCores: Int, val maxMhz: Double)
    private data class SmartInfo(
        val health: Double,
        val powerOnHours: Double?,
        val reallocated: Double?,
        val wearPct: Double?,
        val totalWritten: Double?,
        val tempC: Double?
    )

    private class CpuTimes(
        val user: Long, val nice: Long, val system: Long, val idle: Long,
        val iowait: Long, val irq: Long, val softirq: Long, val steal: Long
    ) {
        fun toLongArray() = longArrayOf(user, nice, system, idle, iowait, irq, softirq, steal)

        constructor(a: LongArray) : this(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7])

        val total: Long get() = user + nice + system + idle + iowait + irq + softirq + steal

        fun busyPct(prev: CpuTimes?): Double? {
            if (prev == null) return null
            val dt = total - prev.total
            if (dt <= 0) return null
            val idleDelta = (idle - prev.idle) + (iowait - prev.iowait)
            return ((dt - idleDelta).toDouble() / dt * 100.0).coerceIn(0.0, 100.0)
        }

        fun userPct(prev: CpuTimes?): Double? = share(prev) { it.user + it.nice }
        fun systemPct(prev: CpuTimes?): Double? = share(prev) { it.system + it.irq + it.softirq }
        fun iowaitPct(prev: CpuTimes?): Double? = share(prev) { it.iowait }
        fun irqPct(prev: CpuTimes?): Double? = share(prev) { it.irq + it.softirq }
        fun stealPct(prev: CpuTimes?): Double? = share(prev) { it.steal }

        private inline fun share(prev: CpuTimes?, pick: (CpuTimes) -> Long): Double? {
            if (prev == null) return null
            val dt = total - prev.total
            if (dt <= 0) return null
            return ((pick(this) - pick(prev)).toDouble() / dt * 100.0).coerceIn(0.0, 100.0)
        }

        companion object {
            fun parse(line: String): CpuTimes? {
                val p = line.trim().split(Regex("\\s+"))
                if (p.size < 8) return null
                fun v(i: Int) = p.getOrNull(i)?.toLongOrNull() ?: 0L
                return CpuTimes(v(1), v(2), v(3), v(4), v(5), v(6), v(7), v(8))
            }
        }
    }

    private class MemInfo {
        var total = 0.0; var available = 0.0; var free = 0.0; var cached = 0.0
        var buffers = 0.0; var swapTotal = 0.0; var swapFree = 0.0; var compressed: Double? = null

        companion object {
        fun read(): MemInfo {
            val text = readText("/proc/meminfo")
            val map = HashMap<String, Double>(32)
            for (line in text.lineSequence()) {
                val key = line.substringBefore(':')
                val kb = line.substringAfter(':').trim().substringBefore(' ').toDoubleOrNull() ?: continue
                map[key] = kb * 1024.0
            }
            val obj = MemInfo()
            obj.total = map["MemTotal"] ?: 0.0
            obj.free = map["MemFree"] ?: 0.0
            obj.cached = (map["Cached"] ?: 0.0) + (map["SReclaimable"] ?: 0.0)
            obj.buffers = map["Buffers"] ?: 0.0
            obj.available = map["MemAvailable"] ?: (obj.free + obj.cached)
            obj.swapTotal = map["SwapTotal"] ?: 0.0
            obj.swapFree = map["SwapFree"] ?: 0.0
            obj.compressed = map["Zswap"]?.takeIf { it > 0 } ?: map["Zram"]?.takeIf { it > 0 }
            return obj
        }
        }
    }
}

// -------------------------------------------------------------------- shell

object Shell {
    /** Runs a command with a hard timeout and returns stdout, or null on failure. */
    fun run(command: List<String>, timeoutMs: Long = 5_000): String? {
        return runCatching {
            val proc = ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
            val done = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!done) {
                proc.destroyForcibly()
                return null
            }
            if (proc.exitValue() != 0) return null
            proc.inputStream.readBytes().toString(Charsets.UTF_8)
        }.getOrNull()
    }

    fun exists(command: String): Boolean = try {
        ProcessBuilder("sh", "-c", "command -v ${command.replace("\"", "")}").start()
            .let { it.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) && it.exitValue() == 0 }
    } catch (_: Exception) {
        false
    }
}

// -------------------------------------------------------------------- nvidia

private object Nvidia {
    data class Info(
        val util: Double, val memTotal: Double, val memUsed: Double, val temp: Double?,
        val power: Double?, val coreClock: Double?, val memClock: Double?, val fan: Double?
    )

    private var cached: Info? = null
    private var at = 0L
    private var description: String? = null
    private var described = false

    fun describe(): String? {
        if (described) return description
        described = true
        description = runCatching {
            val out = Shell.run(listOf("nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader"), 3_000)
                ?.lineSequence()?.firstOrNull()
            out?.trim()
        }.getOrNull()
        return description
    }

    fun query(): Info? {
        val now = System.currentTimeMillis()
        if (now - at < 1_500) return cached
        at = now
        val csv = runCatching {
            Shell.run(
                listOf(
                    "nvidia-smi",
                    "--query-gpu=utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw,clocks.current.graphics,clocks.current.memory,fan.speed",
                    "--format=csv,noheader,nounits"
                ),
                3_000
            )?.lineSequence()?.firstOrNull()
        }.getOrNull() ?: return cached
        val p = csv.split(',').map { it.trim() }
        fun d(i: Int) = p.getOrNull(i)?.toDoubleOrNull()
        cached = Info(
            util = d(0) ?: 0.0, memUsed = (d(1) ?: 0.0) * 1024 * 1024, memTotal = (d(2) ?: 0.0) * 1024 * 1024,
            temp = d(3), power = d(4), coreClock = d(5), memClock = d(6), fan = d(7)
        )
        return cached
    }
}

// -------------------------------------------------------------------- smbios

/**
 * Minimal SMBIOS 2.x/3.x table reader for the fields Pulse needs: system and board identity,
 * processor, and the DDR modules with their configured speed. Strings live after the formatted
 * area, double-NUL terminated.
 */
object Smbios {

    data class System(val manufacturer: String?, val product: String?, val version: String?, val serial: String?)
    data class Bios(val vendor: String?, val version: String?, val releaseDate: String?)
    data class Processor(val socket: String?, val maxSpeedMhz: Double?, val cores: Int?, val threads: Int?, val virtualization: Boolean?)
    data class MemoryDevice(
        val locator: String?, val bank: String?, val sizeGb: Long, val speed: Double?,
        val configuredSpeed: Double?, val manufacturer: String?, val partNumber: String?, val serial: String?
    )

    data class Table(
        val system: System?, val bios: Bios?, val processor: Processor?, val memoryDevices: List<MemoryDevice>
    )

    fun read(): Table {
        val raw = runCatching { Files.readAllBytes(Paths.get("/sys/firmware/dmi/tables/DMI")) }.getOrNull()
            ?: return Table(null, null, null, emptyList())
        return parse(raw)
    }

    fun parse(raw: ByteArray): Table {
        var system: System? = null
        var bios: Bios? = null
        var processor: Processor? = null
        val modules = ArrayList<MemoryDevice>()
        var i = 0
        while (i + 4 <= raw.size) {
            val type = raw[i + 1].toInt() and 0xFF
            val len = raw[i + 2].toInt() and 0xFF
            if (type == 127) break
            if (len < 4 || i + len > raw.size) break
            val formatted = raw.copyOfRange(i, i + len)
            // Strings: after the formatted area, until a double NUL.
            val strings = ArrayList<String>()
            var p = i + len
            if (p < raw.size) {
                val sb = java.io.ByteArrayOutputStream()
                while (p < raw.size) {
                    val b = raw[p].toInt() and 0xFF
                    p++
                    if (b == 0) {
                        if (sb.size() == 0) break
                        strings += sb.toString(Charsets.UTF_8)
                        sb.reset()
                    } else sb.write(b)
                }
            }
            fun str(idx: Int): String? = strings.getOrNull(idx - 1)?.trim()?.ifBlank { null }
            fun u8(off: Int): Int? = if (off < formatted.size) formatted[off].toInt() and 0xFF else null
            fun u16(off: Int): Int? = if (off + 1 < formatted.size)
                (formatted[off].toInt() and 0xFF) or ((formatted[off + 1].toInt() and 0xFF) shl 8) else null

            when (type) {
                0 -> bios = Bios(str(u8(0x04) ?: 0), str(u8(0x05) ?: 0), str(u8(0x08) ?: 0))
                1 -> system = System(str(u8(0x04) ?: 0), str(u8(0x05) ?: 0), str(u8(0x06) ?: 0), str(u8(0x07) ?: 0))
                2 -> if (system == null) system = System(str(u8(0x04) ?: 0), str(u8(0x05) ?: 0), str(u8(0x06) ?: 0), null)
                4 -> {
                    val maxSpeed = u16(0x14)?.toDouble()
                    processor = Processor(
                        socket = str(u8(0x04) ?: 0),
                        maxSpeedMhz = maxSpeed?.takeIf { it > 0 },
                        cores = u8(0x23),
                        threads = u8(0x24),
                        virtualization = u8(0x13)?.let { (it and 0x04) != 0 }
                    )
                }
                17 -> {
                    val sizeWord = u16(0x0C) ?: 0
                    val sizeMb = when {
                        sizeWord == 0 || sizeWord == 0xFFFF -> 0L
                        sizeWord and 0x8000 != 0 -> (sizeWord and 0x7FFF) / 1024L
                        else -> sizeWord.toLong()
                    }
                    if (sizeMb > 0) {
                        val speed = u16(0x15)?.toDouble()
                        val configured = u16(0x20)?.toDouble()
                        modules += MemoryDevice(
                            locator = str(u8(0x10) ?: 0),
                            bank = str(u8(0x11) ?: 0),
                            sizeGb = (sizeMb / 1024.0).roundToLong().coerceAtLeast(1),
                            speed = speed?.takeIf { it > 0 },
                            configuredSpeed = configured?.takeIf { it > 0 },
                            manufacturer = str(u8(0x17) ?: 0),
                            partNumber = str(u8(0x1A) ?: 0),
                            serial = str(u8(0x18) ?: 0)
                        )
                    }
                }
            }
            // Advance past the string area.
            var q = i + len
            if (q + 1 < raw.size) {
                while (q + 1 < raw.size && !(raw[q].toInt() == 0 && raw[q + 1].toInt() == 0)) q++
                q += 2
            } else q = raw.size
            i = q
        }
        return Table(system, bios, processor, modules)
    }
}

// -------------------------------------------------------------------- formatting

private object Format {
    fun maskMac(mac: String?): String {
        if (mac.isNullOrBlank()) return "—"
        val p = mac.split(':')
        if (p.size != 6) return mac
        return "••:••:••:••:••:••"
    }
}

// -------------------------------------------------------------------- utilities

internal fun readText(path: String): String =
    runCatching { File(path).readText().trim() }.getOrDefault("")

internal fun readDouble(path: String): Double =
    runCatching { File(path).readText().trim().toDouble() }.getOrDefault(0.0)

/** Reads the first whitespace-separated token, for pseudo-files such as /proc/uptime. */
internal fun readFirstDouble(path: String): Double =
    runCatching { File(path).readText().trim().split(Regex("\\s+")).first().toDouble() }.getOrDefault(0.0)

/**
 * The three load-average windows from `/proc/loadavg`, or null when the file cannot be read.
 *
 * Returning null rather than a zero array keeps "this platform has no load average" distinct from
 * "this machine is idle", which are very different claims to put in front of a user.
 */
internal fun readLoadAvg(path: String = "/proc/loadavg"): DoubleArray? =
    runCatching {
        val fields = File(path).readText().trim().split(Regex("\\s+"))
        require(fields.size >= 3)
        doubleArrayOf(fields[0].toDouble(), fields[1].toDouble(), fields[2].toDouble())
    }.getOrNull()?.takeIf { v -> v.all { it.isFinite() && it >= 0.0 } }
