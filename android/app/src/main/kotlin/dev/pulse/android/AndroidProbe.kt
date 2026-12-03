package dev.pulse.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import dev.pulse.android.probe.CapState
import dev.pulse.android.probe.Capabilities
import dev.pulse.android.probe.Capability
import dev.pulse.android.probe.Parsers
import dev.pulse.core.model.Format
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Reading
import dev.pulse.core.model.SpecSection
import dev.pulse.core.model.SpecValue
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import java.io.File

/**
 * Whole-machine counters an elevated tier can read where a normal app cannot.
 *
 * Every field is nullable on purpose: a tier that can read `/proc/stat` but not `/proc/meminfo`
 * reports exactly that, and the probe renders the missing half as unavailable. Nothing here is
 * ever defaulted to zero — a zero would be indistinguishable from a real idle machine.
 */
data class TierSystem(
    val cpuTicks: LongArray? = null,
    val memTotalBytes: Double? = null,
    val memAvailableBytes: Double? = null,
    val load: Parsers.LoadAvg? = null,
    val cpuPressure: Parsers.Pressure? = null
)

/**
 * The privileged tier's contribution to the process list, if one is granted.
 *
 * A tier that cannot produce the *whole* table returns null: a half-populated process list looks
 * complete and is therefore worse than an empty one (pulse-10 §2, "the honesty test").
 */
interface ProcessTier {
    fun sample(nowMs: Long): List<ProcessSample>?

    /**
     * System-wide counters from the same shell vantage point. Default is "the tier has none",
     * so a future tier that only knows about processes does not have to implement this.
     */
    fun system(): TierSystem? = null

    val description: String
}

/**
 * The Android probe.
 *
 * Research summary — what this file is careful about, and why:
 *
 *  * `/proc/stat` (system CPU) has been `dontaudit`-denied to `untrusted_app` since Android O, so
 *    the read is attempted, and a denial becomes an honest UNAVAILABLE with the reason, not a 0.
 *    The Shizuku/root tier supplies the real value where it is granted.
 *  * `/proc/net/dev` is restricted from Android 10 for targetSdk ≥ 28; network rates therefore
 *    come from [TrafficStats], which needs no permission (pulse-10 §6).
 *  * `/proc/meminfo` *is* readable, but `MemAvailable` is absent on some API 26 builds, so
 *    [Parsers.availableMemory] falls back to free + cached + buffers.
 *  * `ActivityManager.getRunningAppProcesses` returns this app's own processes only, so the probe
 *    reads `/proc/self/stat` — always readable — and reports *that*, labelled as what it is.
 *  * Battery current is OEM-interpreted and often wrong; [Parsers.batteryCurrentAmps] bounds it to
 *    ±10 A and normalises the sign so a chart can never show a 2 000 A phone.
 */
class AndroidProbe(context: Context) : Probe {

    private val appContext = context.applicationContext

    override val platform: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    override val hostname: String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "android"

    /** Set by the runtime when a Shizuku/root tier becomes available, cleared when it dies. */
    @Volatile
    var tier: ProcessTier? = null

    @Volatile
    var capabilities: List<Capability> = emptyList()
        private set

    // ------------------------------------------------------------------ retained sampler state
    private var lastProcStat: LongArray? = null
    private var lastNetAtMs = 0L
    private var lastRxBytes = -1.0
    private var lastTxBytes = -1.0
    private var lastSelfAtMs = 0L
    private var lastSelfTicks: Long? = null
    private var sysfsCpuDirs: List<File>? = null
    private var sysfsCpuDirsAtMs = 0L
    private var thermalZones: List<Zone>? = null
    private var thermalZonesAtMs = 0L
    private var gpuIdentity: GpuIdentity? = null

    private data class Zone(val index: Int, val file: File, val type: String)

    data class GpuIdentity(val renderer: String, val vendor: String, val glVersion: String)

    // ------------------------------------------------------------------ collect

    override fun collect(nowMs: Long): ProbeResult {
        val out = ArrayList<Reading>(56)
        val caps = ArrayList<Capability>(12)

        // One elevated shell call feeds both CPU and memory; spawning it twice per tick would be
        // wasteful, and the two readings would come from different instants.
        val tierSystem = runCatching { tier?.system() }.getOrNull()

        cpuSystem(out, nowMs, caps, tierSystem)
        cpuFrequency(out, nowMs, caps)
        memory(out, nowMs, caps, tierSystem)
        network(out, nowMs, caps)
        storage(out, nowMs, caps)
        battery(out, nowMs, caps)
        thermal(out, nowMs, caps)

        out += Reading.ok("sys.uptime.sec", SystemClock.elapsedRealtime() / 1000.0, nowMs, Provenance.REPORTED)

        val processes = processes(nowMs, out, caps)
        capabilities = caps
        return ProbeResult(out, processes)
    }

    // ------------------------------------------------------------------ CPU

    private fun cpuSystem(
        out: MutableList<Reading>,
        now: Long,
        caps: MutableList<Capability>,
        tierSystem: TierSystem?
    ) {
        // The direct read succeeds only on a device where SELinux lets this app through (rooted /
        // permissive). On stock Android it throws EACCES and `line` is null — which is the normal
        // case, not an error to hide.
        val line = runCatching {
            File("/proc/stat").useLines { lines -> lines.firstOrNull { it.startsWith("cpu ") } }
        }.getOrNull()

        val direct = Parsers.parseProcStatCpu(line)
        val tierTicks = tierSystem?.cpuTicks
        val ticks = direct ?: tierTicks
        val source = when {
            direct != null -> "/proc/stat"
            tierTicks != null -> "Shizuku · /proc/stat"
            else -> null
        }

        if (ticks != null) {
            val previous = lastProcStat
            lastProcStat = ticks
            val busy = Parsers.busyPct(previous, ticks)
            if (busy == null) {
                out += Reading.unavailable("cpu.total.pct", "waiting for the first tick delta", now)
                caps += Capability(
                    Capabilities.CPU_SYSTEM, "System CPU", CapState.OK,
                    "first sample in progress ($source)"
                )
            } else {
                out += Reading.ok("cpu.total.pct", busy, now)
                Parsers.iowaitPct(previous, ticks)?.let { out += Reading.ok("cpu.iowait.pct", it, now) }
                caps += Capability(Capabilities.CPU_SYSTEM, "System CPU", CapState.OK, source!!)
            }
        } else {
            // No tick counters. Android 16 added a permission-free headroom estimate; when the
            // device implements it, utilization is 100 − headroom and is labelled ESTIMATED,
            // because that is exactly what it is. When it does not, the gap is stated plainly.
            val headroom = cpuHeadroomPct()
            if (headroom != null) {
                out += Reading.ok("cpu.total.pct", (100.0 - headroom).coerceIn(0.0, 100.0), now, Provenance.ESTIMATED)
                out += Reading.ok("cpu.headroom.pct", headroom, now, Provenance.REPORTED)
                caps += Capability(
                    Capabilities.CPU_SYSTEM, "System CPU", CapState.OK,
                    "Android 16 CPU headroom — utilization is 100 − headroom, an estimate"
                )
                caps += Capability(
                    Capabilities.CPU_HEADROOM, "CPU headroom", CapState.OK,
                    "SystemHealthManager.getCpuHeadroom()"
                )
            } else {
                val reason = if (line == null) {
                    "Android hides /proc/stat and /proc/loadavg from apps (SELinux neverallow) — " +
                        "Android 16 CPU headroom or the elevated tier is the only no-root path"
                } else {
                    "/proc/stat returned an unreadable first line"
                }
                out += Reading.unavailable("cpu.total.pct", reason, now)
                out += Reading.unavailable("cpu.iowait.pct", reason, now)
                caps += Capability(
                    Capabilities.CPU_SYSTEM, "System CPU", CapState.ELEVATED, reason,
                    unlock = "System-wide CPU is readable by the shell. Grant the elevated tier to see it."
                )
                caps += Capability(
                    Capabilities.CPU_HEADROOM, "CPU headroom", CapState.UNSUPPORTED,
                    if (Build.VERSION.SDK_INT >= 36) {
                        "getCpuHeadroom() returned no estimate on this device"
                    } else {
                        "needs Android 16 (API 36); this device is API ${Build.VERSION.SDK_INT}"
                    }
                )
                out += Reading.unavailable(
                    "cpu.headroom.pct",
                    if (Build.VERSION.SDK_INT >= 36) "getCpuHeadroom() returned no estimate"
                    else "needs Android 16 (API 36)",
                    now
                )
            }
            lastProcStat = null
        }

        // Load average lives in /proc/loadavg, which the same neverallow covers. Only the
        // elevated tier can supply it, and only then is it shown.
        val load = tierSystem?.load
        if (load != null) {
            out += Reading.ok("sys.load.1m", load.one, now, Provenance.REPORTED)
            out += Reading.ok("sys.load.5m", load.five, now, Provenance.REPORTED)
            out += Reading.ok("sys.load.15m", load.fifteen, now, Provenance.REPORTED)
            caps += Capability(Capabilities.LOAD, "Load average", CapState.OK, "Shizuku · /proc/loadavg")
        } else {
            caps += Capability(
                Capabilities.LOAD, "Load average", CapState.ELEVATED,
                "Android hides /proc/loadavg from apps (SELinux neverallow)",
                unlock = "Readable by the shell; grant the elevated tier."
            )
            val reason = "Android hides /proc/loadavg from apps (SELinux neverallow)"
            out += Reading.unavailable("sys.load.1m", reason, now)
            out += Reading.unavailable("sys.load.5m", reason, now)
            out += Reading.unavailable("sys.load.15m", reason, now)
        }

        cpuPressure(out, now, caps, tierSystem)
    }

    /**
     * Android 16's CPU headroom, the only permission-free whole-device CPU signal on stock
     * Android. Returns null when the API is absent, the device does not implement it, or it
     * reports NaN ("not enough workload to estimate") — all of which mean "no number", not zero.
     */
    private fun cpuHeadroomPct(): Double? {
        if (Build.VERSION.SDK_INT < 36) return null
        return runCatching {
            val health = appContext.getSystemService(android.os.health.SystemHealthManager::class.java)
                ?: return null
            val value = health.getCpuHeadroom(null)
            if (value.isNaN() || value < 0f || value > 100f) null else value.toDouble()
        }.getOrNull()
    }

    /**
     * `/proc/pressure/cpu` (PSI) is a different, honest signal: the share of wall-clock time at
     * least one task was stalled waiting for CPU. AOSP grants untrusted apps no read access to
     * the PSI files, so on stock Android this only succeeds through the elevated tier; the probe
     * tries the direct read anyway (a rooted or permissive device can answer) and reports which
     * source it used. A failed read is a stated gap, never a zero.
     */
    private fun cpuPressure(
        out: MutableList<Reading>,
        now: Long,
        caps: MutableList<Capability>,
        tierSystem: TierSystem?
    ) {
        val direct = Parsers.parsePressure(
            runCatching { File("/proc/pressure/cpu").readText() }.getOrNull()
        )
        val pressure = direct ?: tierSystem?.cpuPressure
        if (pressure == null) {
            val reason = "Android grants apps no read access to /proc/pressure/cpu (SELinux)"
            caps += Capability(
                Capabilities.CPU_PRESSURE, "CPU pressure", CapState.ELEVATED, reason,
                unlock = "Readable by the shell; grant the elevated tier."
            )
            out += Reading.unavailable("cpu.pressure.pct", reason, now)
            return
        }
        val source = if (direct != null) "/proc/pressure/cpu" else "Shizuku · /proc/pressure/cpu"
        out += Reading.ok("cpu.pressure.pct", pressure.avg10, now, Provenance.REPORTED)
        caps += Capability(
            Capabilities.CPU_PRESSURE, "CPU pressure", CapState.OK,
            "$source — share of time tasks stalled on CPU (10 s average)"
        )
    }

    private fun cpuFrequency(out: MutableList<Reading>, now: Long, caps: MutableList<Capability>) {
        if (now - sysfsCpuDirsAtMs > 60_000L || sysfsCpuDirs == null) {
            sysfsCpuDirs = runCatching {
                File("/sys/devices/system/cpu").listFiles()
                    ?.filter { it.isDirectory && it.name.matches(Regex("cpu\\d+")) }
                    ?.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: 0 }
                    ?: emptyList()
            }.getOrDefault(emptyList())
            sysfsCpuDirsAtMs = now
        }
        val dirs = sysfsCpuDirs.orEmpty()
        if (dirs.isEmpty()) {
            caps += Capability(Capabilities.SYSFS_FREQ, "Per-core frequency", CapState.UNSUPPORTED, "no readable cpuN nodes")
            return
        }
        var readable = 0
        var maxMhz = 0.0
        dirs.forEachIndexed { index, dir ->
            val raw = readText(File(dir, "cpufreq/scaling_cur_freq")) ?: readText(File(dir, "cpufreq/cpuinfo_cur_freq"))
            val mhz = Parsers.khzToMhz(raw?.trim()?.toLongOrNull())
            if (mhz != null) {
                readable++
                out += Reading.ok("cpu.core.$index.freq.mhz", mhz, now)
            }
            val max = Parsers.khzToMhz(readText(File(dir, "cpufreq/cpuinfo_max_freq"))?.trim()?.toLongOrNull())
            if (max != null && max > maxMhz) maxMhz = max
        }
        if (maxMhz > 0.0) out += Reading.ok("cpu.freq.max.mhz", maxMhz, now, Provenance.REPORTED)
        caps += if (readable > 0) {
            Capability(Capabilities.SYSFS_FREQ, "Per-core frequency", CapState.OK, "sysfs cpufreq ($readable of ${dirs.size} cores)")
        } else {
            Capability(Capabilities.SYSFS_FREQ, "Per-core frequency", CapState.DENIED, "sysfs cpufreq is not readable to this app")
        }
    }

    // ------------------------------------------------------------------ memory

    private fun memory(
        out: MutableList<Reading>,
        now: Long,
        caps: MutableList<Capability>,
        tierSystem: TierSystem?
    ) {
        val readable = runCatching { File("/proc/meminfo").canRead() }.getOrDefault(false)
        if (!readable) {
            // The kernel file is unreadable: first try the elevated tier's copy of the same file,
            // then the platform's own view, so memory is never simply absent. Say which one it is.
            val tierTotal = tierSystem?.memTotalBytes
            val tierAvailable = tierSystem?.memAvailableBytes
            if (tierTotal != null && tierTotal > 0.0) {
                out += Reading.ok("mem.total.bytes", tierTotal, now, Provenance.REPORTED)
                if (tierAvailable != null) {
                    val used = (tierTotal - tierAvailable).coerceAtLeast(0.0)
                    out += Reading.ok("mem.available.bytes", tierAvailable, now, Provenance.REPORTED)
                    out += Reading.ok("mem.used.bytes", used, now, Provenance.DERIVED)
                    out += Reading.ok(
                        "mem.pressure.pct", (used / tierTotal * 100.0).coerceIn(0.0, 100.0), now,
                        Provenance.DERIVED
                    )
                    caps += Capability(Capabilities.MEMINFO, "Memory", CapState.OK, "Shizuku · /proc/meminfo")
                } else {
                    // Total without available would make "used" equal to total — a fabricated
                    // 100 %. Report the half that is real and name the half that is not.
                    out += Reading.unavailable(
                        "mem.available.bytes",
                        "Shizuku read /proc/meminfo but neither MemAvailable nor MemFree was present",
                        now
                    )
                    caps += Capability(
                        Capabilities.MEMINFO, "Memory", CapState.OK,
                        "Shizuku · /proc/meminfo (total only; available missing)"
                    )
                }
                return
            }
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo().also { mi -> am?.getMemoryInfo(mi) }
            val total = info.totalMem.toDouble()
            val avail = info.availMem.toDouble()
            if (total > 0) {
                out += Reading.ok("mem.total.bytes", total, now, Provenance.REPORTED)
                out += Reading.ok("mem.available.bytes", avail, now, Provenance.REPORTED)
                out += Reading.ok("mem.used.bytes", (total - avail).coerceAtLeast(0.0), now, Provenance.REPORTED)
                out += Reading.ok(
                    "mem.pressure.pct", ((total - avail) / total * 100.0).coerceIn(0.0, 100.0), now, Provenance.DERIVED
                )
            }
            caps += Capability(
                Capabilities.MEMINFO, "Memory", CapState.DENIED,
                "/proc/meminfo denied — showing ActivityManager's total and available instead"
            )
            return
        }

        val info = runCatching {
            File("/proc/meminfo").useLines { lines -> Parsers.parseMeminfo(lines) }
        }.getOrNull()
        if (info == null || info["MemTotal"] == null) {
            out += Reading.unavailable("mem.total.bytes", "/proc/meminfo unreadable", now)
            caps += Capability(Capabilities.MEMINFO, "Memory", CapState.DENIED, "/proc/meminfo unreadable")
            return
        }
        val total = info.getValue("MemTotal")
        val available = Parsers.availableMemory(info) ?: info["MemFree"]
        out += Reading.ok("mem.total.bytes", total, now)
        info["MemFree"]?.let { out += Reading.ok("mem.free.bytes", it, now) }
        info["Cached"]?.let { out += Reading.ok("mem.cached.bytes", it, now) }
        info["Buffers"]?.let { out += Reading.ok("mem.buffers.bytes", it, now) }
        if (available != null) {
            val used = (total - available).coerceAtLeast(0.0)
            out += Reading.ok("mem.available.bytes", available, now)
            out += Reading.ok("mem.used.bytes", used, now)
            out += Reading.ok("mem.pressure.pct", (used / total * 100.0).coerceIn(0.0, 100.0), now, Provenance.DERIVED)
        } else {
            out += Reading.unavailable("mem.available.bytes", "no MemAvailable and no MemFree in /proc/meminfo", now)
        }
        val swapTotal = info["SwapTotal"] ?: 0.0
        if (swapTotal > 0.0) {
            out += Reading.ok("mem.swap.total.bytes", swapTotal, now)
            out += Reading.ok("mem.swap.used.bytes", (swapTotal - (info["SwapFree"] ?: 0.0)).coerceAtLeast(0.0), now)
        }
        val derivedFallback = Parsers.availableMemory(info) == null
        caps += Capability(
            Capabilities.MEMINFO, "Memory", CapState.OK,
            if (derivedFallback) "/proc/meminfo (available derived from free + cached + buffers)" else "/proc/meminfo"
        )
    }

    // ------------------------------------------------------------------ network

    private fun network(out: MutableList<Reading>, now: Long, caps: MutableList<Capability>) {
        // TrafficStats counts every interface since boot and needs no permission: it is the
        // replacement for /proc/net/dev, which Android restricts from API 29.
        val rx = TrafficStats.getTotalRxBytes().toDouble()
        val tx = TrafficStats.getTotalTxBytes().toDouble()
        if (rx < 0 || tx < 0) {
            val reason = "TrafficStats unsupported on this device"
            out += Reading.unavailable("net.total.rx.rate", reason, now)
            out += Reading.unavailable("net.total.tx.rate", reason, now)
            caps += Capability(Capabilities.NETWORK, "Network rates", CapState.UNSUPPORTED, reason)
        } else {
            val prevAt = lastNetAtMs
            val prevRx = lastRxBytes
            val prevTx = lastTxBytes
            lastNetAtMs = now
            lastRxBytes = rx
            lastTxBytes = tx
            val down = if (prevAt > 0) Parsers.rate(prevRx, rx, prevAt, now) else null
            val up = if (prevAt > 0) Parsers.rate(prevTx, tx, prevAt, now) else null
            if (down == null || up == null) {
                out += Reading.unavailable("net.total.rx.rate", "waiting for the first counter delta", now)
                out += Reading.unavailable("net.total.tx.rate", "waiting for the first counter delta", now)
            } else {
                out += Reading.ok("net.total.rx.rate", down, now, Provenance.DERIVED)
                out += Reading.ok("net.total.tx.rate", up, now, Provenance.DERIVED)
            }
            caps += Capability(Capabilities.NETWORK, "Network rates", CapState.OK, "TrafficStats (all interfaces, since boot)")
        }

        wifi(out, now)
    }

    private fun wifi(out: MutableList<Reading>, now: Long) {
        val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val info = runCatching { wm.connectionInfo }.getOrNull() ?: return
        if (!runCatching { wm.isWifiEnabled }.getOrDefault(false)) return
        val rssi = info.rssi
        if (rssi != 0 && rssi >= -120) {
            out += Reading.ok("net.wifi.rssi.dbm", rssi.toDouble(), now, Provenance.REPORTED)
        }
        val link = runCatching { info.linkSpeed }.getOrDefault(-1)
        if (link > 0) {
            out += Reading.ok("net.wifi.tx.rate", link * 1_000_000.0, now, Provenance.REPORTED)
        }
    }

    // ------------------------------------------------------------------ storage

    private fun storage(out: MutableList<Reading>, now: Long, caps: MutableList<Capability>) {
        runCatching {
            val dir = Environment.getDataDirectory().absolutePath
            val stat = StatFs(dir)
            val total = stat.blockCountLong * stat.blockSizeLong
            val free = stat.availableBlocksLong * stat.blockSizeLong
            val used = (total - free).coerceAtLeast(0L)
            out += Reading.ok("vol.root.used.bytes", used.toDouble(), now)
            out += Reading.ok("vol.root.free.bytes", free.toDouble(), now)
            out += Reading.ok(
                "vol.root.used.pct",
                if (total > 0L) used.toDouble() / total * 100.0 else 0.0,
                now, Provenance.DERIVED
            )
            caps += Capability(Capabilities.STORAGE, "Storage", CapState.OK, "StatFs on ${Environment.getDataDirectory().name}")
        }.onFailure {
            val reason = "StatFs failed: ${it.message}"
            out += Reading.unavailable("vol.root.used.pct", reason, now)
            caps += Capability(Capabilities.STORAGE, "Storage", CapState.UNSUPPORTED, reason)
        }
    }

    // ------------------------------------------------------------------ battery

    private fun battery(out: MutableList<Reading>, now: Long, caps: MutableList<Capability>) {
        val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val intent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (intent == null && bm == null) {
            caps += Capability(Capabilities.BATTERY, "Battery", CapState.UNSUPPORTED, "no battery on this device")
            return
        }

        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) {
            out += Reading.ok("power.battery.pct", level * 100.0 / scale, now, Provenance.REPORTED)
        } else {
            out += Reading.unavailable("power.battery.pct", "level not reported", now)
        }

        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (tenths != Int.MIN_VALUE) out += Reading.ok("power.battery.temp.c", tenths / 10.0, now, Provenance.REPORTED)

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        out += Reading.ok("power.ac.online", if (charging) 1.0 else 0.0, now, Provenance.REPORTED)

        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1

        // Current: only plausible values survive. `current_now` is the single most lied-to number
        // on Android — units and sign are OEM-defined (pulse-10 §6).
        val microAmps = runCatching { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }
            .getOrNull()
        val amps = Parsers.batteryCurrentAmps(microAmps?.toLong(), charging)
        if (amps != null && voltageMv > 0) {
            val watts = amps * (voltageMv / 1000.0)
            if (kotlin.math.abs(watts) <= 500.0) {
                out += Reading.ok("power.battery.rate.w", watts, now, Provenance.ESTIMATED)
            }
        }

        val health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        if (health == BatteryManager.BATTERY_HEALTH_OVERHEAT || health == BatteryManager.BATTERY_HEALTH_DEAD) {
            // EXTRA_HEALTH is an enum, not a percentage, so there is no honest number to show.
            out += Reading.unavailable("power.battery.health.pct", "battery reports a fault state", now)
        }

        // Time remaining. The platform constant that reports it (`DISCHARGE_TIME_REMAIN`) is
        // hidden from the public SDK, so the number is derived from two public ones instead:
        // charge left (µAh) over the draw we already validated (A). It is an estimate — the
        // discharge curve is neither linear nor known to us — and is labelled ESTIMATED for it.
        val chargeUah = runCatching { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }
            .getOrNull()
        if (!charging && chargeUah != null && chargeUah > 0 && amps != null && amps < -0.01) {
            val est = (chargeUah / 1_000_000.0) / -amps * 3600.0
            if (est in 60.0..7 * 24 * 3600.0) {
                out += Reading.ok("power.battery.time.remaining", est, now, Provenance.ESTIMATED)
            }
        }

        caps += Capability(Capabilities.BATTERY, "Battery", CapState.OK, "BatteryManager broadcast")
    }

    // ------------------------------------------------------------------ thermal

    private fun thermal(out: MutableList<Reading>, now: Long, caps: MutableList<Capability>) {
        // Platform-level status (API 29+): coarse but always truthful about throttling.
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && Build.VERSION.SDK_INT >= 29) {
            val status = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
            out += Reading.ok("thermal.throttle.active", if (status >= PowerManager.THERMAL_STATUS_MODERATE) 1.0 else 0.0, now, Provenance.REPORTED)
        }

        // Raw zones: readable on many builds, denied on others. Cache the directory listing.
        if (now - thermalZonesAtMs > 60_000L || thermalZones == null) {
            thermalZones = runCatching {
                File("/sys/class/thermal").listFiles { f -> f.isDirectory && f.name.startsWith("thermal_zone") }
                    ?.mapNotNull { dir ->
                        val index = dir.name.removePrefix("thermal_zone").toIntOrNull() ?: return@mapNotNull null
                        Zone(index, File(dir, "temp"), readText(File(dir, "type"))?.trim() ?: "")
                    }?.sortedBy { it.index }
                    ?: emptyList()
            }.getOrDefault(emptyList())
            thermalZonesAtMs = now
        }
        val zones = thermalZones.orEmpty()
        if (zones.isEmpty()) {
            caps += Capability(
                Capabilities.THERMAL_RAW, "Thermal zones", CapState.DENIED,
                "/sys/class/thermal is not readable to this app"
            )
        } else {
            var cpuZone: Double? = null
            for (zone in zones) {
                val degrees = Parsers.parseMilliDegrees(readText(zone.file)) ?: continue
                out += Reading.ok("thermal.zone.${zone.index}.c", degrees, now, Provenance.REPORTED)
                val type = zone.type.lowercase()
                if ((type.contains("cpu") || type.contains("x86_pkg") || type.contains("soc") || type.contains("ap")) &&
                    (cpuZone == null || degrees > cpuZone)
                ) {
                    cpuZone = degrees
                }
            }
            cpuZone?.let { out += Reading.ok("cpu.temp.pkg.c", it, now, Provenance.REPORTED) }
            caps += Capability(
                Capabilities.THERMAL_RAW, "Thermal zones", CapState.OK,
                "${zones.size} zones${if (cpuZone == null) " (no CPU-typed zone)" else ""}"
            )
        }
        if (pm != null && Build.VERSION.SDK_INT >= 29) {
            val status = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
            caps += Capability(
                Capabilities.THERMAL, "Thermal status", CapState.OK,
                "PowerManager thermal status $status/6"
            )
        } else {
            caps += Capability(
                Capabilities.THERMAL, "Thermal status", CapState.UNSUPPORTED,
                "needs API 29+ (device is API ${Build.VERSION.SDK_INT})"
            )
        }
    }

    // ------------------------------------------------------------------ processes (T0)

    private fun processes(now: Long, out: MutableList<Reading>, caps: MutableList<Capability>): List<ProcessSample> {
        // Pulse's own CPU is readable at every tier (own /proc/self/stat), so it is emitted
        // before the elevated branch: turning Shizuku on must not remove a series that was
        // already measured. The first tick has no baseline, so the series says it is waiting
        // rather than printing a fabricated 0 %.
        val line = runCatching {
            File("/proc/self/stat").readLines().firstOrNull()
        }.getOrNull()
        val self = Parsers.parseSelfStat(line)
        val ownPct = self?.let { s ->
            val ticks = s.utime + s.stime
            val elapsed = if (lastSelfAtMs > 0) now - lastSelfAtMs else -1L
            val pct = if (elapsed > 0) Parsers.processCpuPct(lastSelfTicks, ticks, elapsed) else null
            lastSelfAtMs = now
            lastSelfTicks = ticks
            pct
        }
        if (ownPct != null) {
            out += Reading.ok("cpu.own.pct", ownPct, now)
            caps += Capability(
                Capabilities.CPU_OWN, "Pulse CPU", CapState.OK, "/proc/self/stat — this app's own CPU"
            )
        } else {
            out += Reading.unavailable("cpu.own.pct", "waiting for the first tick delta", now)
            caps += Capability(
                Capabilities.CPU_OWN, "Pulse CPU",
                if (self == null) CapState.DENIED else CapState.OK,
                if (self == null) "/proc/self/stat unreadable" else "/proc/self/stat — first sample in progress"
            )
        }

        val elevated = runCatching { tier?.sample(now) }.getOrNull()
        if (elevated != null) {
            caps += Capability(
                Capabilities.PROCESSES_ALL, "All processes", CapState.OK, tier?.description ?: "elevated tier"
            )
            caps += Capability(
                Capabilities.PROCESSES_SELF, "Own process",
                if (self == null) CapState.DENIED else CapState.OK,
                if (self == null) "/proc/self/stat unreadable" else "/proc/self/stat"
            )
            return elevated
        }

        caps += Capability(
            Capabilities.PROCESSES_ALL, "All processes", CapState.ELEVATED,
            "Android does not let an app see other apps' processes",
            unlock = Capabilities.shizukuUnlock
        )

        // Own process only. This is the T0 floor: one real row, explicitly labelled, instead of a
        // list that pretends to be the machine.
        if (self == null) {
            caps += Capability(Capabilities.PROCESSES_SELF, "Own process", CapState.DENIED, "/proc/self/stat unreadable")
            return emptyList()
        }
        caps += Capability(Capabilities.PROCESSES_SELF, "Own process", CapState.OK, "/proc/self/stat")

        val pageSize = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE).toLong() }.getOrDefault(4096L)
        val rss = self.rssPages * pageSize
        val bootMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val startedMs = bootMs + (self.startTimeTicks / 100.0 * 1000.0).toLong()

        // Read/write bytes for our own UID: the per-process counters under /proc/<pid>/io are not
        // readable for a normal app, so this row says the fields we do have and leaves the rest
        // at zero rather than inventing an I/O rate.
        return listOf(
            ProcessSample(
                pid = self.pid,
                ppid = self.ppid,
                name = self.comm.ifBlank { "pulse" },
                exePath = runCatching { File("/proc/self/exe").canonicalPath }.getOrNull(),
                cmdline = runCatching { File("/proc/self/cmdline").readBytes().decodeToString().trim('\u0000') }.getOrNull(),
                user = "u0_a${android.os.Process.myUid() % 100000}",
                state = when (self.state) {
                    'R' -> ProcessState.RUNNING
                    'S' -> ProcessState.SLEEPING
                    'T', 't' -> ProcessState.STOPPED
                    'Z' -> ProcessState.ZOMBIE
                    'D' -> ProcessState.STOPPED
                    else -> ProcessState.UNKNOWN
                },
                cpuPct = ownPct ?: 0.0,
                rssBytes = rss,
                privateBytes = rss,
                virtualBytes = self.vsizeBytes,
                threads = self.threads,
                startTimeMs = startedMs
            )
        )
    }

    // ------------------------------------------------------------------ inventory (spec sheet)

    override fun spec(nowMs: Long): SystemSpec {
        val runtime = Runtime.getRuntime()
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mem = ActivityManager.MemoryInfo().also { info -> am?.getMemoryInfo(info) }
        val dm = appContext.resources.displayMetrics

        val gpu = gpuIdentity ?: runCatching { glIdentity() }.getOrNull()?.also { gpuIdentity = it }
        val batteryLevel = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
                val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (l >= 0 && s > 0) l * 100 / s else null
            }
        }.getOrNull()

        val sections = listOf(
            SpecSection(
                "Device",
                listOf(
                    SpecValue("Manufacturer", Build.MANUFACTURER ?: "unknown", Provenance.REPORTED),
                    SpecValue("Brand", Build.BRAND ?: "unknown", Provenance.REPORTED),
                    SpecValue("Model", Build.MODEL ?: "unknown", Provenance.REPORTED),
                    SpecValue("Device", Build.DEVICE ?: "unknown", Provenance.REPORTED),
                    SpecValue("Board", Build.BOARD ?: "unknown", Provenance.REPORTED),
                    SpecValue("Hardware", Build.HARDWARE ?: "unknown", Provenance.REPORTED),
                    SpecValue("ABIs", Build.SUPPORTED_ABIS.joinToString(", "), Provenance.REPORTED),
                    SpecValue(
                        "SoC",
                        if (Build.VERSION.SDK_INT >= 31) (Build.SOC_MODEL ?: Build.HARDWARE ?: "unknown")
                        else Build.HARDWARE ?: "unknown",
                        Provenance.REPORTED
                    )
                ),
                note = "Reported by Android. A phone does not expose the SMBIOS/SPD detail a desktop does."
            ),
            SpecSection(
                "System",
                listOf(
                    SpecValue("Android", "${Build.VERSION.RELEASE ?: "unknown"} (API ${Build.VERSION.SDK_INT})", Provenance.REPORTED),
                    SpecValue("Security patch", Build.VERSION.SECURITY_PATCH ?: "unknown", Provenance.REPORTED),
                    SpecValue("Kernel", System.getProperty("os.version") ?: "unknown", Provenance.REPORTED),
                    SpecValue("Uptime", Format.duration(SystemClock.elapsedRealtime() / 1000.0), Provenance.REPORTED)
                )
            ),
            SpecSection(
                "Compute",
                listOf(
                    SpecValue("CPU cores", runtime.availableProcessors().toString(), Provenance.REPORTED),
                    SpecValue("CPU max clock", readText(File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq"))?.trim()?.toLongOrNull()
                        ?.let { Parsers.khzToMhz(it)?.let { mhz -> "${mhz.toInt()} MHz" } } ?: "not exposed", Provenance.REPORTED),
                    SpecValue("Total memory", Format.bytes((mem?.totalMem ?: 0L).toDouble()), Provenance.REPORTED),
                    SpecValue("App heap limit", Format.bytes(runtime.maxMemory().toDouble()), Provenance.REPORTED),
                    SpecValue("Page size", "${runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096)} bytes", Provenance.REPORTED)
                ),
                note = "Clock and per-core detail come from sysfs, which some builds keep from apps."
            ),
            SpecSection(
                "Graphics",
                if (gpu != null) listOf(
                    SpecValue("Renderer", gpu.renderer, Provenance.REPORTED),
                    SpecValue("Vendor", gpu.vendor, Provenance.REPORTED),
                    SpecValue("OpenGL ES", gpu.glVersion, Provenance.REPORTED),
                    SpecValue("GL ES version", "%.1f".format(am?.deviceConfigurationInfo?.glEsVersion ?: 0.0), Provenance.REPORTED)
                ) else listOf(SpecValue("Renderer", "not exposed by this device", Provenance.MEASURED, sensitive = false)),
                note = if (gpu == null) "A GL context could not be created here; Android has no API that returns the GPU name." else null
            ),
            SpecSection(
                "Display",
                listOf(
                    SpecValue("Resolution", "${dm.widthPixels} × ${dm.heightPixels} px", Provenance.REPORTED),
                    SpecValue("Density", "${dm.densityDpi} dpi (${dm.density}×)", Provenance.REPORTED),
                    SpecValue("Refresh rate", "%.0f Hz".format(runCatching {
                        (appContext.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)
                            ?.defaultDisplay?.refreshRate ?: 60f
                    }.getOrDefault(60f)), Provenance.REPORTED)
                )
            ),
            SpecSection(
                "Battery",
                if (batteryLevel != null) listOf(
                    SpecValue("Charge", "$batteryLevel %", Provenance.REPORTED),
                    SpecValue("Capacity", "not exposed to apps", Provenance.MEASURED)
                ) else listOf(SpecValue("Charge", "no battery", Provenance.REPORTED)),
                note = "Android does not report battery capacity in mAh to third-party apps."
            )
        )
        return SystemSpec(hostname, platform, sections, nowMs)
    }

    override fun close() {
        gpuIdentity = null
        tier = null
    }

    // ------------------------------------------------------------------ helpers

    private fun readText(file: File): String? = runCatching {
        if (!file.canRead()) null else file.readText().trim()
    }.getOrNull()

    /**
     * GPU identity through a throwaway EGL context: Android's only way to learn the renderer.
     * If any step fails — and on several builds they do — the spec sheet shows an explicit
     * "not exposed" row instead of an invented vendor string.
     */
    private fun glIdentity(): GpuIdentity? = runCatching {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val init = intArrayOf(0, 0)
        if (!EGL14.eglInitialize(display, init, 0, init, 1)) return null

        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val numConfigs = intArrayOf(0)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            EGL14.eglTerminate(display)
            return null
        }
        val ctx = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
            EGL14.eglTerminate(display)
            return null
        }
        val surface = EGL14.eglCreatePbufferSurface(
            display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        if (surface == null || !EGL14.eglMakeCurrent(display, surface, surface, ctx)) {
            EGL14.eglDestroyContext(display, ctx)
            EGL14.eglTerminate(display)
            return null
        }
        val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown"
        val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown"
        val version = GLES20.glGetString(GLES20.GL_VERSION) ?: "unknown"

        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, ctx)
        EGL14.eglTerminate(display)
        GpuIdentity(renderer, vendor, version)
    }.getOrNull()
}
