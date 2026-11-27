package dev.pulse.core

import dev.pulse.core.alerts.AlertEngine
import dev.pulse.core.alerts.AlertRule
import dev.pulse.core.alerts.Comparator
import dev.pulse.core.alerts.Severity
import dev.pulse.core.insights.InsightEngine
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlertsInsightsTest {

    private fun snapshot(values: Map<String, Double>, processes: List<ProcessSample> = emptyList()): Snapshot {
        val map = values.mapValues { Reading(it.key, it.value, MetricState.Ok, Provenance.MEASURED, 0) }
        return Snapshot(0, 0, 0.0, map, processes)
    }

    private fun proc(name: String, cpu: Double, rss: Long) = ProcessSample(
        1, 0, name, null, null, "user", ProcessState.RUNNING, cpu, rss, rss, rss, 1, 0
    )

    @Test
    fun alertNeedsForWindowAndHysteresisBeforeClear() {
        val engine = AlertEngine(listOf(
            AlertRule(1, "cpu.total.pct", "CPU high", Comparator.GT, 90.0, 85.0, 2, 3, Severity.WARN)
        ))
        assertTrue(engine.evaluate(snapshot(mapOf("cpu.total.pct" to 95.0)), 0).isEmpty())
        val fired = engine.evaluate(snapshot(mapOf("cpu.total.pct" to 95.0)), 2_000)
        assertEquals(1, fired.size)
        assertTrue(fired.first().active)
        assertTrue(engine.evaluate(snapshot(mapOf("cpu.total.pct" to 80.0)), 3_000).isEmpty())
        val cleared = engine.evaluate(snapshot(mapOf("cpu.total.pct" to 80.0)), 6_100)
        assertTrue(cleared.isNotEmpty())
        assertTrue(cleared.first().clearedAtMs != null)
        assertTrue(engine.activeEvents().isEmpty())
    }

    @Test
    fun quietHoursSuppressFiringButNotEvaluation() {
        val engine = AlertEngine(listOf(
            AlertRule(2, "cpu.total.pct", "CPU high", Comparator.GT, 90.0, 85.0, 0, 1, Severity.WARN, quietFromMinute = 0, quietToMinute = 1439)
        ))
        val now = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertTrue(engine.evaluate(snapshot(mapOf("cpu.total.pct" to 99.0)), now).isEmpty())
    }

    @Test
    fun insightsAreEvidenceBasedAndNeverInventProblems() {
        val quiet = InsightEngine.generate(snapshot(mapOf(
            "cpu.total.pct" to 12.0, "mem.total.bytes" to 16e9, "mem.used.bytes" to 6e9,
            "vol.root.used.pct" to 42.0
        )))
        assertEquals(1, quiet.size)
        assertEquals("all.nominal", quiet.first().id)

        val busy = InsightEngine.generate(snapshot(
            mapOf(
                "cpu.total.pct" to 97.0, "mem.total.bytes" to 16e9, "mem.used.bytes" to 15.4e9,
                "vol.root.used.pct" to 97.5, "power.battery.pct" to 9.0, "power.ac.online" to 0.0
            ),
            listOf(proc("chrome", 640.0, 4_000_000_000), proc("code", 120.0, 900_000_000))
        ))
        assertTrue(busy.size >= 4)
        assertEquals("cpu.saturated", busy.first().id)
        assertTrue(busy.all { it.evidence.isNotEmpty() })
        assertTrue(busy.any { it.id == "disk.full" })
        assertTrue(busy.any { it.id == "battery.low" })
    }
}
