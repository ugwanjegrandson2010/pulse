package dev.pulse.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import dev.pulse.core.model.Format
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.SpecSection
import dev.pulse.core.model.SpecValue
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import java.io.File

/**
 * The Android probe.
 *
 * Android is Linux, so CPU, memory, network and storage come from the same `/proc` and `StatFs`
 * sources the desktop Linux probe reads; battery and thermal come from the platform APIs, and
 * the hardware inventory from `Build`.
 *
 * There is deliberately **no process table**: an unprivileged app cannot see other apps'
 * processes, so [collect] returns an empty list rather than a partial one, and the Processes
 * screen says so instead of pretending.
 */
class AndroidProbe(context: Context) : Probe {

    private val appContext = context.applicationContext

    override val platform: String = "Android ${Build.VERSION.RELEASE}"

    override val hostname: String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "android"

    private var lastTicks: LongArray? = null
    private var lastNetAt = 0L
    private var lastRx = -1.0
    private var lastTx = -1.0

    override fun collect(nowMs: Long): ProbeResult {
        val out = ArrayList<Reading>(16)
        cpu(out, nowMs)
        memory(out, nowMs)
        network(out, nowMs)
        storage(out, nowMs)
        battery(out, nowMs)
        out += Reading.ok("sys.uptime.sec", SystemClock.elapsedRealtime() / 1000.0, nowMs, Provenance.REPORTED)
        return ProbeResult(out, emptyList())
    }

    override fun spec(nowMs: Long): SystemSpec {
        val runtime = Runtime.getRuntime()
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mem = ActivityManager.MemoryInfo().also { info -> am?.getMemoryInfo(info) }
        val sections = listOf(
            SpecSection(
                "Device",
                listOf(
                    SpecValue("Manufacturer", Build.MANUFACTURER ?: "unknown", Provenance.REPORTED),
                    SpecValue("Model", Build.MODEL ?: "unknown", Provenance.REPORTED),
                    SpecValue("Device", Build.DEVICE ?: "unknown", Provenance.REPORTED),
                    SpecValue("Board", Build.BOARD ?: "unknown", Provenance.REPORTED),
                    SpecValue("Hardware", Build.HARDWARE ?: "unknown", Provenance.REPORTED),
                    SpecValue("ABIs", Build.SUPPORTED_ABIS.joinToString(", "), Provenance.REPORTED)
                )
            ),
            SpecSection(
                "System",
                listOf(
                    SpecValue("Android", Build.VERSION.RELEASE ?: "unknown", Provenance.REPORTED),
                    SpecValue("API level", Build.VERSION.SDK_INT.toString(), Provenance.REPORTED),
                    SpecValue("Security patch", Build.VERSION.SECURITY_PATCH ?: "unknown", Provenance.REPORTED),
                    SpecValue("Kernel", System.getProperty("os.version") ?: "unknown", Provenance.REPORTED)
                )
            ),
            SpecSection(
                "Compute",
                listOf(
                    SpecValue("CPU cores", runtime.availableProcessors().toString(), Provenance.REPORTED),
                    SpecValue("Total memory", Format.bytes((mem?.totalMem ?: 0L).toDouble()), Provenance.REPORTED),
                    SpecValue("App heap limit", Format.bytes(runtime.maxMemory().toDouble()), Provenance.REPORTED)
                ),
                note = "Android does not expose memory-module, GPU or firmware detail to apps."
            )
        )
        return SystemSpec(hostname, platform, sections, nowMs)
    }

    // ------------------------------------------------------------------ /proc

    private fun cpu(out: MutableList<Reading>, now: Long) {
        val parts = procLine("/proc/stat", "cpu ")?.trim()?.split(Regex("\\s+"))
        val ticks = parts?.drop(1)?.mapNotNull { it.toLongOrNull() }
        if (ticks == null || ticks.size < 4) {
            out += Reading.unavailable("cpu.total.pct", "Android denied /proc/stat", now)
            return
        }
        val prev = lastTicks
        lastTicks = ticks.toLongArray()
        if (prev == null || prev.size < ticks.size) {
            out += Reading.unavailable("cpu.total.pct", "waiting for the first tick delta", now)
            return
        }
        var dTotal = 0L
        var dIdle = 0L
        var dIo = 0L
        for (i in ticks.indices) {
            val d = ticks[i] - prev[i]
            if (d < 0) continue
            dTotal += d
            if (i == 3 || i == 4) dIdle += d // idle + iowait is time the CPU did not do work
            if (i == 4) dIo += d
        }
        if (dTotal <= 0) {
            out += Reading.unavailable("cpu.total.pct", "no tick delta between samples", now)
            return
        }
        out += Reading.ok("cpu.total.pct", ((dTotal - dIdle).toDouble() / dTotal * 100.0).coerceIn(0.0, 100.0), now)
        out += Reading.ok("cpu.iowait.pct", (dIo.toDouble() / dTotal * 100.0).coerceIn(0.0, 100.0), now)
    }

    private fun memory(out: MutableList<Reading>, now: Long) {
        val info = HashMap<String, Double>()
        val file = File("/proc/meminfo")
        if (!file.canRead()) {
            out += Reading.unavailable("mem.total.bytes", "Android denied /proc/meminfo", now)
            return
        }
        runCatching {
            file.forEachLine { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) return@forEachLine
                val kb = line.substring(colon + 1).trim().substringBefore(' ').toDoubleOrNull()
                if (kb != null) info[line.substring(0, colon)] = kb * 1024.0
            }
        }.onFailure {
            out += Reading.unavailable("mem.total.bytes", "Unreadable /proc/meminfo", now)
            return
        }
        val total = info["MemTotal"]
        val available = info["MemAvailable"] ?: info["MemFree"]
        if (total == null || total <= 0.0) {
            out += Reading.unavailable("mem.total.bytes", "MemTotal missing", now)
            return
        }
        out += Reading.ok("mem.total.bytes", total, now)
        if (available != null) {
            val used = (total - available).coerceAtLeast(0.0)
            out += Reading.ok("mem.available.bytes", available, now)
            out += Reading.ok("mem.used.bytes", used, now)
            out += Reading.ok("mem.pressure.pct", (used / total * 100.0).coerceIn(0.0, 100.0), now, Provenance.DERIVED)
        }
        info["Cached"]?.let { out += Reading.ok("mem.cached.bytes", it, now) }
        val swapTotal = info["SwapTotal"] ?: 0.0
        if (swapTotal > 0.0) {
            out += Reading.ok("mem.swap.total.bytes", swapTotal, now)
            out += Reading.ok("mem.swap.used.bytes", (swapTotal - (info["SwapFree"] ?: 0.0)).coerceAtLeast(0.0), now)
        }
    }

    private fun network(out: MutableList<Reading>, now: Long) {
        val file = File("/proc/net/dev")
        if (!file.canRead()) {
            out += Reading.unavailable("net.total.rx.rate", "Android denied /proc/net/dev", now)
            return
        }
        var rx = 0.0
        var tx = 0.0
        var seen = false
        runCatching {
            file.forEachLine { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) return@forEachLine
                if (line.substring(0, colon).trim() == "lo") return@forEachLine
                val cols = line.substring(colon + 1).trim().split(Regex("\\s+"))
                if (cols.size < 9) return@forEachLine
                rx += cols[0].toDoubleOrNull() ?: 0.0
                tx += cols[8].toDoubleOrNull() ?: 0.0
                seen = true
            }
        }.onFailure {
            out += Reading.unavailable("net.total.rx.rate", "Unreadable /proc/net/dev", now)
            return
        }
        if (!seen) {
            out += Reading.unavailable("net.total.rx.rate", "no non-loopback interface", now)
            return
        }
        val prevAt = lastNetAt
        val prevRx = lastRx
        val prevTx = lastTx
        lastNetAt = now
        lastRx = rx
        lastTx = tx
        if (prevAt <= 0L || now <= prevAt || prevRx < 0.0) {
            out += Reading.unavailable("net.total.rx.rate", "waiting for the first counter delta", now)
            return
        }
        val secs = (now - prevAt) / 1000.0
        out += Reading.ok("net.total.rx.rate", ((rx - prevRx) / secs).coerceAtLeast(0.0), now, Provenance.DERIVED)
        out += Reading.ok("net.total.tx.rate", ((tx - prevTx) / secs).coerceAtLeast(0.0), now, Provenance.DERIVED)
    }

    private fun storage(out: MutableList<Reading>, now: Long) {
        runCatching {
            val stat = StatFs(appContext.filesDir.absolutePath)
            val total = stat.blockCountLong * stat.blockSizeLong
            val free = stat.availableBlocksLong * stat.blockSizeLong
            val used = (total - free).coerceAtLeast(0L)
            out += Reading.ok("vol.root.used.bytes", used.toDouble(), now)
            out += Reading.ok("vol.root.free.bytes", free.toDouble(), now)
            out += Reading.ok(
                "vol.root.used.pct",
                if (total > 0L) used.toDouble() / total * 100.0 else 0.0,
                now,
                Provenance.DERIVED
            )
        }.onFailure {
            out += Reading.unavailable("vol.root.used.pct", "StatFs failed: ${it.message}", now)
        }
    }

    private fun battery(out: MutableList<Reading>, now: Long) {
        val intent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (intent == null) {
            out += Reading.unavailable("power.battery.pct", "no battery broadcast on this device", now)
            return
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            out += Reading.ok("power.battery.pct", level * 100.0 / scale, now, Provenance.REPORTED)
        } else {
            out += Reading.unavailable("power.battery.pct", "level not reported", now)
        }
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tenths != Int.MIN_VALUE) {
            out += Reading.ok("power.battery.temp.c", tenths / 10.0, now, Provenance.REPORTED)
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        out += Reading.ok("power.ac.online", if (charging) 1.0 else 0.0, now, Provenance.REPORTED)
    }

    private fun procLine(path: String, prefix: String): String? = runCatching {
        File(path).useLines { lines -> lines.firstOrNull { it.startsWith(prefix) } }
    }.getOrNull()
}
