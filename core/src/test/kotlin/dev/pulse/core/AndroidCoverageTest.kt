package dev.pulse.core

import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.pipeline.ProbeResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Android coverage work added series that only one platform emits. This guards the seam that
 * broke once during that work: a probe may only emit ids the registry knows, because
 * [MonitorPipeline] drops anything else as "unknown" and the metric then disappears without an
 * error. A typo in a series string is the failure mode, so the ids are checked literally.
 */
class AndroidCoverageTest {

    private val series = listOf(
        "cpu.headroom.pct" to 37.5,
        "cpu.pressure.pct" to 1.25,
        "cpu.own.pct" to 3.0,
        "sys.load.1m" to 0.5,
        "sys.load.5m" to 0.4,
        "sys.load.15m" to 0.3
    )

    @Test
    fun coverageSeriesAreRegistered() {
        series.forEach { (id, _) ->
            assertTrue(MetricRegistry.isRegistered(id), "unregistered Android coverage series: $id")
        }
    }

    @Test
    fun coverageSeriesSurviveIngest() {
        val pipeline = MonitorPipeline()
        val now = 1_000_000L
        val readings = series.map { (id, value) -> Reading.ok(id, value, now, Provenance.REPORTED) }
        val snapshot = pipeline.ingest(ProbeResult(readings), now, "phone", "android")

        assertEquals(0L, pipeline.stats.unknownSeries, "the pipeline dropped a registered series")
        series.forEach { (id, value) ->
            assertEquals(value, snapshot.readings[id]?.value, "value lost for $id")
        }
    }
}
