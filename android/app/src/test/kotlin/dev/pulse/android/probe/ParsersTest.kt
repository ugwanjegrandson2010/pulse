package dev.pulse.android.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture tests for the kernel parsers — the layer where a wrong column or a sign mistake
 * silently produces a plausible-looking wrong number.
 *
 * These are plain JVM tests on purpose: no Android, no I/O, so they run identically in CI and on
 * a developer's laptop, and a failure points at the parse rather than at the device.
 */
class ParsersTest {

    // ------------------------------------------------------------------ /proc/stat

    private val statLine = "cpu  100 0 50 800 40 5 10 2 0 0"
    private val statLineNext = "cpu  150 0 70 850 60 6 12 3 0 0"

    @Test
    fun `aggregate cpu line parses into field order`() {
        val ticks = Parsers.parseProcStatCpu(statLine)
        requireNotNull(ticks)
        assertEquals(100L, ticks[0])  // user
        assertEquals(50L, ticks[2])   // system
        assertEquals(800L, ticks[3])  // idle
        assertEquals(40L, ticks[4])   // iowait
    }

    @Test
    fun `per-core lines and junk are rejected rather than misread as the aggregate`() {
        // "cpu0 ..." starts with "cpu" too: taking the first match would report core 0 as the
        // whole machine, which on a mostly-idle 8-core phone is a wildly wrong headline number.
        assertNull(Parsers.parseProcStatCpu("cpu0 1 2 3 4 5 6 7 8 9 10"))
        assertNull(Parsers.parseProcStatCpu("intr 12345"))
        assertNull(Parsers.parseProcStatCpu("cpu"))
        assertNull(Parsers.parseProcStatCpu(null))
    }

    @Test
    fun `busy percent is computed from the delta, not from the absolute counters`() {
        val prev = Parsers.parseProcStatCpu(statLine)!!
        val curr = Parsers.parseProcStatCpu(statLineNext)!!
        // delta: total = 50+0+20+50+20+1+2+1 = 144, idle = 50+20 = 70 -> busy = 74/144
        val busy = Parsers.busyPct(prev, curr)
        requireNotNull(busy)
        assertEquals(74.0 / 144.0 * 100.0, busy, 0.01)
    }

    @Test
    fun `a delta with no elapsed time returns null, never zero`() {
        val ticks = Parsers.parseProcStatCpu(statLine)!!
        // "0 %" would read as an idle machine; the honest answer is that no time passed.
        assertNull(Parsers.busyPct(ticks, ticks.copyOf()))
        assertNull(Parsers.busyPct(null, ticks))
    }

    @Test
    fun `a full counter reset reports no data rather than a negative or invented number`() {
        val prev = Parsers.parseProcStatCpu(statLine)!!
        val afterReset = Parsers.parseProcStatCpu("cpu  1 0 1 1 0 0 0 0 0 0")!!
        // Every field went backwards, so there is no measurable interval between the two samples.
        // The two wrong answers are a negative percentage and a confident 0 % / 100 %; the honest
        // one is null, which the UI renders as "—". Same contract as the desktop's `dt <= 0`.
        assertNull(Parsers.busyPct(prev, afterReset))
        // A *partial* reset (one field wrapped, the rest advanced) still yields a real reading:
        // the wrapped field's delta is dropped instead of dragging the sum below zero.
        val partial = Parsers.parseProcStatCpu("cpu  150 0 70 850 60 0 12 3 0 0")!!
        val busy = Parsers.busyPct(prev, partial)
        requireNotNull(busy)
        assertTrue("a partial reset still yields a bounded percentage", busy >= 0.0 && busy <= 100.0)
    }

    @Test
    fun `iowait share uses only field five`() {
        val prev = Parsers.parseProcStatCpu(statLine)!!
        val curr = Parsers.parseProcStatCpu(statLineNext)!!
        val io = Parsers.iowaitPct(prev, curr)
        requireNotNull(io)
        assertEquals(20.0 / 144.0 * 100.0, io, 0.01)
        assertNull(Parsers.iowaitPct(prev, prev.copyOf()))
    }

    // ------------------------------------------------------------------ /proc/meminfo

    @Test
    fun `meminfo converts kibibytes to bytes and keeps the kernel spelling`() {
        val info = Parsers.parseMeminfo(
            listOf(
                "MemTotal:       16384000 kB",
                "MemFree:         512000 kB",
                "MemAvailable:   4096000 kB",
                "Cached:         2048000 kB",
                "Buffers:          1024 kB",
                "SwapTotal:      8192000 kB"
            ).asSequence()
        )
        assertEquals(16384000L * 1024, info.getValue("MemTotal").toLong())
        assertEquals(4096000L * 1024, info.getValue("MemAvailable").toLong())
        assertEquals(6, info.size)
    }

    @Test
    fun `meminfo falls back to free plus cached plus buffers when MemAvailable is absent`() {
        val old = Parsers.parseMeminfo(
            listOf(
                "MemFree:   1000 kB",
                "Cached:    2000 kB",
                "Buffers:    100 kB"
            ).asSequence()
        )
        assertEquals(3100L * 1024, Parsers.availableMemory(old)!!.toLong())
        // With MemAvailable present it wins outright — the kernel's own estimate is better.
        val modern = old + mapOf("MemAvailable" to 9000.0 * 1024)
        assertEquals(9000L * 1024, Parsers.availableMemory(modern)!!.toLong())
        assertNull(Parsers.availableMemory(emptyMap()))
    }

    @Test
    fun `meminfo lines without a colon or a number are ignored, not parsed as zero`() {
        val info = Parsers.parseMeminfo(listOf("garbage line", "VmallocTotal: not a number").asSequence())
        assertTrue(info.isEmpty())
    }

    // ------------------------------------------------------------------ /proc/self/stat

    // 26 fields after comm: state ppid pgrp session tty_nr tpgid flags minflt cminflt majflt
    // cmajflt utime stime cutime cstime priority nice num_threads itrealvalue starttime vsize rss
    private val selfStat =
        "4242 (pulse worker) S 1 4242 4242 0 -1 4194304 100 0 0 0 30 12 0 0 20 0 6 0 " +
            "123456 987654432 1500 2147483647"

    @Test
    fun `self stat parses pid, comm with spaces, and the fixed-index fields`() {
        val stat = Parsers.parseSelfStat(selfStat)
        requireNotNull(stat)
        assertEquals(4242L, stat.pid)
        assertEquals("pulse worker", stat.comm)  // comm may contain spaces
        assertEquals('S', stat.state)
        assertEquals(1L, stat.ppid)
        assertEquals(30L, stat.utime)
        assertEquals(12L, stat.stime)
        assertEquals(6, stat.threads)
        assertEquals(123456L, stat.startTimeTicks)
        assertEquals(987654432L, stat.vsizeBytes)
        assertEquals(1500L, stat.rssPages)
    }

    @Test
    fun `self stat rejects a truncated or unbalanced line`() {
        assertNull(Parsers.parseSelfStat("4242 (pulse"))
        assertNull(Parsers.parseSelfStat("4242 pulse) S 1 2 3"))
        assertNull(Parsers.parseSelfStat(null))
    }

    @Test
    fun `process cpu percent is percent of one core`() {
        // 100 ticks at 100 Hz over 2 s = 1 s of CPU = 50 % of one core.
        val pct = Parsers.processCpuPct(previousTicks = 1_000, currentTicks = 1_100, elapsedMs = 2_000)
        requireNotNull(pct)
        assertEquals(50.0, pct, 0.01)
        assertNull(Parsers.processCpuPct(null, 100, 2_000))
        assertNull(Parsers.processCpuPct(100, 90, 2_000))   // counter went backwards
        assertNull(Parsers.processCpuPct(100, 200, 0))      // no elapsed time
    }

    // ------------------------------------------------------------------ sysfs values

    @Test
    fun `milli-degrees scale down and absurd values become null`() {
        assertEquals(45.2, Parsers.parseMilliDegrees("45200")!!, 0.001)
        assertEquals(-5.0, Parsers.parseMilliDegrees(" -5000\n")!!, 0.001)
        assertEquals(45.0, Parsers.parseMilliDegrees("45")!!, 0.001)  // already degrees
        // A misread must never become a 45000 °C temperature on a chart.
        assertNull(Parsers.parseMilliDegrees("45000000"))
        assertNull(Parsers.parseMilliDegrees("not a number"))
        assertNull(Parsers.parseMilliDegrees(null))
    }

    @Test
    fun `khz converts to mhz only for values that could be a real clock`() {
        assertEquals(1804.8, Parsers.khzToMhz(1_804_800)!!, 0.001)
        assertNull(Parsers.khzToMhz(0))
        assertNull(Parsers.khzToMhz(-100))
        assertNull(Parsers.khzToMhz(99_000_000))
        assertNull(Parsers.khzToMhz(null))
    }

    @Test
    fun `battery current sign is normalised and implausible OEM values are dropped`() {
        // -500000 µA discharging is half an amp out of the cell: negative = discharging.
        assertEquals(-0.5, Parsers.batteryCurrentAmps(-500_000, charging = false)!!, 0.0001)
        // The same magnitude while plugged in is positive.
        assertEquals(0.5, Parsers.batteryCurrentAmps(500_000, charging = true)!!, 0.0001)
        // A milliamp-reporting OEM: 2000 "µA" that is really 2000 mA.
        assertEquals(-2.0, Parsers.batteryCurrentAmps(2_000_000, charging = false)!!, 0.0001)
        assertNull(Parsers.batteryCurrentAmps(Int.MAX_VALUE.toLong(), false))
        assertNull(Parsers.batteryCurrentAmps(500_000_000L, false))  // 500 A: not a phone
        assertNull(Parsers.batteryCurrentAmps(0, false))
    }

    @Test
    fun `rate guards against counter resets and backwards clocks`() {
        assertEquals(500.0, Parsers.rate(1_000.0, 2_000.0, 0, 2_000)!!, 0.001)
        assertNull(Parsers.rate(2_000.0, 1_000.0, 0, 2_000))  // interface bounced
        assertNull(Parsers.rate(1.0, 2.0, 2_000, 1_000))      // clock went backwards
        assertNull(Parsers.rate(-1.0, 2.0, 0, 1_000))
    }

    // ------------------------------------------------------------------ /proc/pressure

    @Test
    fun `pressure parses the some line and ignores full and junk`() {
        val raw = """
            some avg10=1.23 avg60=0.45 avg300=0.12 total=12345678
            full avg10=0.00 avg60=0.00 avg300=0.00 total=0
        """.trimIndent()
        val p = Parsers.parsePressure(raw)
        requireNotNull(p)
        assertEquals(1.23, p.avg10, 0.001)
        assertEquals(0.45, p.avg60, 0.001)
        assertEquals(0.12, p.avg300, 0.001)
        assertEquals(12_345_678L, p.totalUs)
        // A "full"-only file is not the signal we asked for.
        assertNull(Parsers.parsePressure("full avg10=0.00 avg60=0.00 avg300=0.00 total=0"))
        assertNull(Parsers.parsePressure("some avg10=not-a-number"))
        assertNull(Parsers.parsePressure("some avg10=101 avg60=0 avg300=0 total=1"))
        assertNull(Parsers.parsePressure(null))
    }

    // ------------------------------------------------------------------ load average

    @Test
    fun `load average takes the three leading numbers and rejects junk`() {
        val load = Parsers.parseLoadAvg("0.52 0.58 0.59 1/1234 5678\n")
        requireNotNull(load)
        assertEquals(0.52, load.one, 0.001)
        assertEquals(0.58, load.five, 0.001)
        assertEquals(0.59, load.fifteen, 0.001)
        assertNull(Parsers.parseLoadAvg("0.52 0.58"))
        assertNull(Parsers.parseLoadAvg("-1 0 0"))
        assertNull(Parsers.parseLoadAvg(null))
    }

    // ------------------------------------------------------------------ ps TIME

    @Test
    fun `ps time parses hh mm ss, mm ss and day prefixes`() {
        assertEquals(90.0, Parsers.parsePsTime("00:01:30")!!, 0.001)
        assertEquals(754.0, Parsers.parsePsTime("12:34")!!, 0.001)
        assertEquals(3_600.0, Parsers.parsePsTime("01:00:00")!!, 0.001)
        assertEquals(86_400.0 + 3_661.0, Parsers.parsePsTime("1-01:01:01")!!, 0.001)
        assertEquals(42.0, Parsers.parsePsTime("42")!!, 0.001)
        assertNull(Parsers.parsePsTime(""))
        assertNull(Parsers.parsePsTime("not-time"))
        assertNull(Parsers.parsePsTime("1:2:3:4"))
        assertNull(Parsers.parsePsTime(null))
    }

    // ------------------------------------------------------------------ cumulative CPU ms

    @Test
    fun `cumulative cpu milliseconds become percent of one core`() {
        // 500 ms of CPU over a 2 s window is a quarter of one core.
        assertEquals(25.0, Parsers.cpuPctFromCumulativeMs(1_000, 1_500, 2_000)!!, 0.001)
        assertNull(Parsers.cpuPctFromCumulativeMs(null, 1_500, 2_000))  // no baseline
        assertNull(Parsers.cpuPctFromCumulativeMs(2_000, 1_000, 2_000)) // counter reset
        assertNull(Parsers.cpuPctFromCumulativeMs(1_000, 1_500, 0))     // no elapsed time
    }
}
