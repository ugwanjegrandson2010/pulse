package dev.pulse.android.probe

/**
 * Pure parsers for the kernel files Pulse reads on Android.
 *
 * They live apart from [dev.pulse.android.AndroidProbe] on purpose: this is the layer where a
 * wrong column or a signed/unsigned mistake silently produces plausible-looking nonsense, so every
 * function here is a plain function of a string — no Android types, no I/O — and is covered by
 * fixture tests in `ParsersTest`.
 */
object Parsers {

    /**
     * `/proc/stat`'s aggregate CPU line:
     *   `cpu  user nice system idle iowait irq softirq steal guest guest_nice`
     * Returns the tick counts in field order (index 0 = user), or null if the line is not there.
     */
    fun parseProcStatCpu(line: String?): LongArray? {
        if (line == null) return null
        val trimmed = line.trim()
        if (!trimmed.startsWith("cpu")) return null
        val afterName = trimmed.substring(3)
        // The aggregate line is the only one whose field name is exactly "cpu": "cpu0 ..." and
        // friends start with the same three characters, and taking one of those would report a
        // single core as the whole machine.
        if (afterName.isNotEmpty() && !afterName[0].isWhitespace()) return null
        val rest = afterName.trim()
        if (rest.isEmpty()) return null
        val parts = rest.split(Regex("\\s+"))
        if (parts.size < 4) return null
        val ticks = parts.mapNotNull { it.toLongOrNull() }
        if (ticks.size < 4) return null
        return ticks.toLongArray()
    }

    /**
     * Percentage busy from two jiffy samples. `idle` counts idle + iowait, which is the usual
     * convention and the one that keeps a mostly-idle phone from reading 100 %.
     *
     * Returns null when the delta carries no time at all (first sample, clock wrap, or a device
     * that refuses to advance) — never 0.0, because "no data" rendered as "0 %" is a lie.
     */
    fun busyPct(previous: LongArray?, current: LongArray?): Double? {
        if (previous == null || current == null) return null
        if (previous.size != current.size || current.size < 4) return null
        var dTotal = 0L
        var dIdle = 0L
        var dIo = 0L
        for (i in current.indices) {
            val d = current[i] - previous[i]
            if (d < 0) continue // counter reset (CPU hotplug, reboot, hypervisor restart)
            dTotal += d
            if (i == 3 || i == 4) dIdle += d
            if (i == 4) dIo += d
        }
        if (dTotal <= 0) return null
        return ((dTotal - dIdle).toDouble() / dTotal * 100.0).coerceIn(0.0, 100.0)
    }

    /** The iowait share of the same delta, or null under the same conditions as [busyPct]. */
    fun iowaitPct(previous: LongArray?, current: LongArray?): Double? {
        if (previous == null || current == null || previous.size != current.size || current.size < 5) return null
        var dTotal = 0L
        var dIo = 0L
        for (i in current.indices) {
            val d = current[i] - previous[i]
            if (d < 0) continue
            dTotal += d
            if (i == 4) dIo += d
        }
        if (dTotal <= 0) return null
        return (dIo.toDouble() / dTotal * 100.0).coerceIn(0.0, 100.0)
    }

    /**
     * `/proc/meminfo` in kibibytes → bytes. Keys keep their kernel spelling ("MemTotal").
     * Only the first number on the line is taken; a "12345 67890" form would otherwise be parsed
     * as a substring, which is how off-by-a-factor bugs are born.
     */
    fun parseMeminfo(lines: Sequence<String>): Map<String, Double> {
        val out = HashMap<String, Double>()
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim()
            val rest = line.substring(colon + 1).trim()
            val number = rest.substringBefore(' ').toDoubleOrNull() ?: continue
            out[key] = number * 1024.0
        }
        return out
    }

    /**
     * Available memory, with the fallback the spec requires: `MemAvailable` only exists from Linux
     * 3.14 and is missing on some API 26 builds, so fall back to free + cached + buffers — never
     * to free alone, which would report an almost-empty phone.
     */
    fun availableMemory(info: Map<String, Double>): Double? {
        info["MemAvailable"]?.let { return it }
        val free = info["MemFree"] ?: return null
        val cached = info["Cached"] ?: 0.0
        val buffers = info["Buffers"] ?: 0.0
        return free + cached + buffers
    }

    /**
     * `/proc/self/stat`: pid, comm (in parentheses and possibly containing spaces), then fields.
     * Indexes after comm are kernel-defined (see proc(5)): 13 utime, 14 stime, 21 starttime,
     * 22 vsize, 23 rss in pages.
     */
    data class SelfStat(
        val pid: Long,
        val comm: String,
        val ppid: Long,
        val state: Char,
        val utime: Long,
        val stime: Long,
        val startTimeTicks: Long,
        val vsizeBytes: Long,
        val rssPages: Long,
        val threads: Int
    )

    fun parseSelfStat(line: String?): SelfStat? {
        if (line == null) return null
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 0 || close < open) return null
        val pid = line.substring(0, open).trim().toLongOrNull() ?: return null
        val comm = line.substring(open + 1, close)
        val tail = line.substring(close + 1).trim().split(Regex("\\s+"))
        // tail[0] is field 3 (state). After comm the kernel's numbering is fixed (proc(5)):
        // tail[11]=utime(14) tail[12]=stime(15) tail[17]=num_threads(20)
        // tail[19]=starttime(22) tail[20]=vsize(23) tail[21]=rss(24).
        if (tail.size < 22) return null
        val utime = tail[11].toLongOrNull() ?: return null
        val stime = tail[12].toLongOrNull() ?: return null
        val threads = tail[17].toIntOrNull() ?: 0
        val startTime = tail[19].toLongOrNull() ?: return null
        val vsize = tail[20].toLongOrNull() ?: return null
        val rss = tail[21].toLongOrNull() ?: return null
        return SelfStat(
            pid = pid,
            comm = comm,
            ppid = tail[1].toLongOrNull() ?: 0L,
            state = tail[0].firstOrNull() ?: '?',
            utime = utime,
            stime = stime,
            startTimeTicks = startTime,
            vsizeBytes = vsize,
            rssPages = rss,
            threads = threads
        )
    }

    /** Busy percent for one process between two jiffy samples, in percent of one core. */
    fun processCpuPct(previousTicks: Long?, currentTicks: Long, elapsedMs: Long, clockTicksPerSec: Long = 100): Double? {
        if (previousTicks == null || elapsedMs <= 0) return null
        val delta = currentTicks - previousTicks
        if (delta < 0) return null
        val seconds = elapsedMs / 1000.0
        if (seconds <= 0.0) return null
        return (delta.toDouble() / clockTicksPerSec / seconds * 100.0).coerceIn(0.0, 100_000.0)
    }

    /**
     * A sysfs temperature node: a plain integer in milli-degrees Celsius (e.g. `45200`), sometimes
     * with trailing whitespace or a unit suffix. Returns degrees C, or null for anything unparseable
     * — a garbage read must never become a 45000 °C reading.
     */
    fun parseMilliDegrees(raw: String?): Double? {
        if (raw == null) return null
        val token = raw.trim().substringBefore(' ')
        val value = token.toLongOrNull() ?: return null
        // The Linux hwmon/thermal ABI writes milli-degrees (45200 == 45.2 °C). Anything still
        // absurd after scaling is a misread, and a misread must come back null rather than as a
        // reading: a 45000 °C "temperature" would poison every chart it touched.
        val degrees = if (kotlin.math.abs(value) >= 1000) value / 1000.0 else value.toDouble()
        if (degrees < -100.0 || degrees > 250.0) return null
        return degrees
    }

    /** `/sys/.../scaling_cur_freq` reports kHz; the registry wants MHz. */
    fun khzToMhz(khz: Long?): Double? = khz?.takeIf { it > 0 && it < 10_000_000 }?.div(1000.0)

    /**
     * Battery current in amperes from `BATTERY_PROPERTY_CURRENT_NOW` (microamps) with the OEM sign
     * convention normalised: *positive = discharging* is the project-wide convention (pulse-06 §5).
     * Anything outside ±10 A is discarded — several OEMs report milliamps, and one reports a
     * constant of `Int.MAX_VALUE`; neither may reach a chart.
     */
    fun batteryCurrentAmps(rawMicroAmps: Long?, charging: Boolean): Double? {
        if (rawMicroAmps == null) return null
        if (rawMicroAmps == Long.MIN_VALUE || rawMicroAmps == Int.MAX_VALUE.toLong()) return null
        var amps = rawMicroAmps / 1_000_000.0
        // Plausibility first, reinterpretation second: a phone battery moves under ~10 A, so
        // anything larger is a bad reading, not a differently-scaled good one. (Reinterpreting
        // first is what turns a 500 A spike into a plausible-looking 0.5 A.)
        if (kotlin.math.abs(amps) > 10.0) return null
        if (amps != 0.0 && kotlin.math.abs(amps) < 0.01) {
            // Below 10 mA the number cannot be a battery current in microamps: some OEMs write
            // milliamps into the same node (2000 = 2 A), so give that one chance to be read as
            // what it plausibly is before giving up on the sample.
            amps = rawMicroAmps / 1_000.0
            if (kotlin.math.abs(amps) > 10.0) return null
        }
        if (amps == 0.0) return null
        return if (charging) kotlin.math.abs(amps) else -kotlin.math.abs(amps)
    }

    /** Rate from two monotonic byte counters, guarding against reset and backwards time. */
    fun rate(previous: Double, current: Double, previousMs: Long, currentMs: Long): Double? {
        if (previous < 0 || current < 0 || currentMs <= previousMs) return null
        val delta = current - previous
        if (delta < 0) return null // counter reset (interface bounce)
        return delta / ((currentMs - previousMs) / 1000.0)
    }

    // ------------------------------------------------------------------ pressure / load

    /**
     * One PSI ("pressure stall information") line, e.g.
     *   `some avg10=1.23 avg60=0.45 avg300=0.12 total=12345678`
     *
     * `avg10/60/300` are the percentage of wall-clock time at least one task was stalled on the
     * resource over 10 s / 60 s / 5 min. That is a genuinely different signal from utilisation:
     * a machine can be 100 % busy and healthy, or 20 % busy and stalling. We expose it as its own
     * series rather than folding it into "CPU %", because conflating the two would be dishonest.
     *
     * Only the `some` line is used; `full` (all tasks stalled) is absent for CPU on most kernels.
     */
    data class Pressure(val avg10: Double, val avg60: Double, val avg300: Double, val totalUs: Long)

    fun parsePressure(raw: String?): Pressure? {
        if (raw == null) return null
        val line = raw.lineSequence().firstOrNull { it.trim().startsWith("some ") } ?: return null
        val fields = HashMap<String, String>()
        for (token in line.trim().split(Regex("\\s+"))) {
            val eq = token.indexOf('=')
            if (eq > 0) fields[token.substring(0, eq)] = token.substring(eq + 1)
        }
        val avg10 = fields["avg10"]?.toDoubleOrNull() ?: return null
        val avg60 = fields["avg60"]?.toDoubleOrNull() ?: return null
        val avg300 = fields["avg300"]?.toDoubleOrNull() ?: return null
        if (avg10 !in 0.0..100.0 || avg60 !in 0.0..100.0 || avg300 !in 0.0..100.0) return null
        return Pressure(avg10, avg60, avg300, fields["total"]?.toLongOrNull() ?: 0L)
    }

    /** `/proc/loadavg`: `0.52 0.58 0.59 1/1234 5678` — the first three numbers only. */
    data class LoadAvg(val one: Double, val five: Double, val fifteen: Double)

    fun parseLoadAvg(raw: String?): LoadAvg? {
        if (raw == null) return null
        val parts = raw.trim().split(Regex("\\s+"))
        if (parts.size < 3) return null
        val one = parts[0].toDoubleOrNull() ?: return null
        val five = parts[1].toDoubleOrNull() ?: return null
        val fifteen = parts[2].toDoubleOrNull() ?: return null
        if (one < 0.0 || five < 0.0 || fifteen < 0.0) return null
        return LoadAvg(one, five, fifteen)
    }

    /**
     * `ps -o TIME` cumulative CPU as seconds. toybox prints `HH:MM:SS`; some builds print
     * `MM:SS`, and a long-running process can carry a `D-` day prefix. Anything else is null —
     * a misread TIME would turn into a CPU percentage for the wrong process.
     */
    fun parsePsTime(raw: String?): Double? {
        if (raw == null) return null
        var text = raw.trim()
        if (text.isEmpty()) return null
        var days = 0L
        val dash = text.indexOf('-')
        if (dash > 0) {
            days = text.substring(0, dash).toLongOrNull() ?: return null
            text = text.substring(dash + 1)
        }
        val parts = text.split(':')
        val seconds = when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toLongOrNull() ?: return null
                h * 3600 + m * 60 + s
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val s = parts[1].toLongOrNull() ?: return null
                m * 60 + s
            }
            1 -> parts[0].toLongOrNull() ?: return null
            else -> return null
        }
        if (seconds < 0) return null
        return (days * 86_400 + seconds).toDouble()
    }

    /**
     * CPU percentage from two cumulative millisecond counters over an elapsed window, expressed
     * as percent of one core (matching [processCpuPct]). Used for `ps` TIME deltas in the
     * elevated tier, which are cumulative seconds rather than jiffies.
     *
     * Returns null on a counter reset or a non-advancing clock, never a fabricated zero.
     */
    fun cpuPctFromCumulativeMs(previousMs: Long?, currentMs: Long, elapsedMs: Long): Double? {
        if (previousMs == null || elapsedMs <= 0L) return null
        val delta = currentMs - previousMs
        if (delta < 0L) return null
        return (delta.toDouble() / elapsedMs * 100.0).coerceIn(0.0, 100_000.0)
    }
}
