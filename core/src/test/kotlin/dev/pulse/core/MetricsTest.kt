package dev.pulse.core

import dev.pulse.core.metrics.Bucket
import dev.pulse.core.metrics.Chunk
import dev.pulse.core.metrics.ChunkSink
import dev.pulse.core.metrics.RateMeter
import dev.pulse.core.metrics.RingBuffer
import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.pipeline.ProbeResult
import dev.pulse.core.chart.AxisMath
import dev.pulse.core.demo.ScenarioLibrary
import dev.pulse.core.demo.SyntheticMachine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetricsTest {

    @Test
    fun rateMeterIgnoresFirstSampleAndHandlesReset() {
        val m = RateMeter(smoothing = 1.0)
        assertNull(m.update("nic", 1000.0, 0))
        assertEquals(100.0, m.update("nic", 1200.0, 2000)!!, 0.001)
        assertEquals(0.0, m.update("nic", 10.0, 3000)!!, 0.001)  // reset, not negative
    }

    @Test
    fun rateMeterDoesNotSpikeAfterSleep() {
        val m = RateMeter(maxGapMs = 10_000, smoothing = 1.0)
        m.update("nic", 0.0, 0)
        val rate = m.update("nic", 100_000.0, 600_000)!!
        assertEquals(10_000.0, rate, 0.001)  // delta / maxGap, not delta / 600 s
    }

    @Test
    fun ringBufferKeepsGapsAndWindow() {
        val ring = RingBuffer(8)
        ring.append(1000, 1.0)
        ring.append(2000, null)
        ring.append(3000, 3.0)
        assertEquals(3, ring.count)
        assertEquals(1.0, ring.valueAt(0))
        assertNull(ring.valueAt(1))
        assertEquals(3.0, ring.lastValue())
        val stats = ring.stats(1500)
        assertEquals(1, stats.count)
        assertEquals(3.0, stats.last)
        assertEquals(null, ring.copySince(4000).last)
    }

    @Test
    fun ringDownsamplePreservesExtremes() {
        val ring = RingBuffer(1000)
        repeat(1000) { i -> ring.append(i.toLong() * 1000, if (i == 500) 99.0 else 1.0) }
        val down = ring.copyAll().downsampleAvg(50)
        assertEquals(50, down.size)
        assertEquals(99.0, ring.copyAll().valueRange()!!.endInclusive, 0.0)
    }

    @Test
    fun rollupProducesWeightedBucketsAndPartialChunks() {
        val chunks = ArrayList<Chunk>()
        val sink = object : ChunkSink {
            override fun write(chunk: Chunk) { chunks += chunk }
        }
        val pipeline = RollupPipeline("dev", sink, listOf(10, 60))
        for (s in 0 until 120) pipeline.accept("cpu.total.pct", s.toLong(), s.toDouble())
        pipeline.flush(120)

        val ten = chunks.filter { it.resSec == 10 }
        assertTrue(ten.isNotEmpty())
        val first = ten.minBy { it.startTs }
        // One column covers all 12 closed 10 s buckets; the chunk is 256-wide, not 10-wide.
        assertEquals(12, first.count)
        assertEquals(4.5f, first.avg[0], 1e-4f)
        assertEquals(114.5f, first.avg[11], 1e-4f)

        val sixty = chunks.filter { it.resSec == 60 }
        assertTrue(sixty.isNotEmpty())
        val buckets = sixty.flatMap { c -> c.avg.mapIndexed { i, v -> Bucket(c.startTs + i * 60L, 1, v.toDouble(), 0.0, 0.0) } }
        assertEquals(2, buckets.size)
        assertEquals(29.5, buckets[0].avg, 0.01)
        assertEquals(89.5, buckets[1].avg, 0.01)
    }

    @Test
    fun repeatedFlushKeepsEveryEarlierBucket() {
        val chunks = ArrayList<Chunk>()
        val sink = object : ChunkSink {
            override fun write(chunk: Chunk) { chunks += chunk }
        }
        val pipeline = RollupPipeline("dev", sink, listOf(10))
        for (s in 0 until 60) pipeline.accept("cpu.total.pct", s.toLong(), s.toDouble())
        pipeline.flush(60)                       // mid-run flush, as the app does every minute
        for (s in 60 until 120) pipeline.accept("cpu.total.pct", s.toLong(), s.toDouble())
        pipeline.flush(120)

        val last = chunks.last()
        val real = last.avg.indices.filter { !last.avg[it].isNaN() }
        // The second flush must replace the row with a superset, not restart the column: before
        // the fix the stored chunk held only the buckets written after the first flush.
        assertEquals(12, real.size)
        assertEquals(4.5f, last.avg[0], 1e-4f)
        assertEquals(114.5f, last.avg[11], 1e-4f)
        // Two writes: the partial column at the mid-run flush, then its superset at shutdown.
        assertEquals(2, chunks.size)
        assertEquals(6, chunks.first().count)
    }

    @Test
    fun axisUsesNiceNumbers() {
        val axis = AxisMath.nice(0.0, 93.0, 5)
        assertEquals(0.0, axis.min)
        assertEquals(100.0, axis.max)
        assertEquals(6, axis.ticks.size)
        assertTrue(axis.ticks.contains(60.0))
    }

    @Test
    fun pipelineDropsUnknownAndRejectsOutOfRange() {
        val pipeline = MonitorPipeline(ringCapacity = 32)
        val now = 1_000_000L
        val result = ProbeResult(listOf(
            Reading.ok("cpu.total.pct", 250.0, now),
            Reading.ok("made.up.series", 5.0, now),
            Reading.ok("net.eth0.rx.rate", 100.0, now),
            Reading.ok("net.eth0.tx.rate", 50.0, now),
            Reading.ok("mem.total.bytes", 1000.0, now),
            Reading.ok("mem.available.bytes", 400.0, now)
        ))
        val snap = pipeline.ingest(result, now, "test", "JVM")
        assertTrue(snap.reading("cpu.total.pct").state is MetricState.Error)
        assertEquals(1.0, pipeline.stats.unknownSeries.toDouble())
        assertEquals(100.0, snap.value("net.total.rx.rate")!!, 0.001)
        assertEquals(600.0, snap.value("mem.used.bytes")!!, 0.001)
        assertTrue(snap.coverage.total > 20)
        assertTrue(snap.coverage.measured >= 2)
        assertNotNull(snap.reading("sys.handle.count").state.reasonOrNull)
        assertFalse(snap.reading("sys.handle.count").state.isOk)
    }

    @Test
    fun formatNeverProducesRawUnlabelledBytes() {
        val nb = "\u00A0"  // typographic non-breaking space before every unit
        assertEquals("1.5${nb}kB", Format.bytes(1500.0))
        assertEquals("1.0${nb}GiB", Format.bytesIec(1073741824.0))
        assertEquals("1,024", Format.number(1024.0))
        assertEquals("3${nb}h 4${nb}min", Format.duration(11040.0))
        assertEquals("12.3${nb}%", Format.percent(12.34, 1))
        assertEquals("••••••••1234", Format.maskIdentifier("abcdefgh1234"))
        assertEquals("••:••:••:••:••:••", Format.maskMac("aa:bb:cc:dd:ee:ff"))
        assertTrue(Format.bytes(Double.NaN) == "—")
    }

    @Test
    fun syntheticMachineIsDeterministicAndRegistered() {
        val machine = SyntheticMachine(ScenarioLibrary.byId("dev"))
        val at = 1_700_000_000_000L
        val a = machine.snapshot(at)
        val b = machine.snapshot(at)
        assertEquals(a.readings.mapValues { it.value.value }, b.readings.mapValues { it.value.value })
        assertTrue(a.processes.size >= 15)
        assertTrue(a.processes.first().cpuPct >= a.processes.last().cpuPct)
        assertTrue(a.value("cpu.total.pct")!! in 0.0..100.0)
        for (id in a.readings.keys) {
            assertTrue(dev.pulse.core.metrics.MetricRegistry.isRegistered(id), "unregistered emitted id $id")
        }
        assertTrue(a.spec!!.sections.size >= 6)
    }

    @Test
    fun syntheticHistoryHasNoHoles() {
        val machine = SyntheticMachine(ScenarioLibrary.byId("pressure"))
        val points = machine.history("mem.used.bytes", 0, 3600, 120)
        assertEquals(120, points.size)
        assertTrue(points.all { it.avg.isFinite() && it.avg > 0 })
    }
}
