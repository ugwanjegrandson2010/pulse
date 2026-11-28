package dev.pulse.core.alerts

import dev.pulse.core.model.Snapshot

enum class Severity { INFO, WARN, CRITICAL }

enum class Comparator { GT, LT, OUTSIDE }

data class AlertRule(
    val id: Long,
    val seriesKey: String,
    val label: String,
    val comparator: Comparator,
    val threshold: Double,
    val clearThreshold: Double? = null,
    val forSec: Int = 3,
    val clearSec: Int = 30,
    val severity: Severity = Severity.WARN,
    val enabled: Boolean = true,
    val quietFromMinute: Int? = null,
    val quietToMinute: Int? = null
)

data class AlertEvent(
    val ruleId: Long,
    val label: String,
    val severity: Severity,
    val firedAtMs: Long,
    val peak: Double,
    val current: Double,
    val clearedAtMs: Long? = null,
    val acknowledged: Boolean = false
) {
    val active: Boolean get() = clearedAtMs == null
}

/** The default rule set, shared by the desktop app and the TUI so alerts never drift. */
fun defaultAlertRules(): List<AlertRule> = listOf(
    AlertRule(1, "cpu.total.pct", "CPU above 90 %", Comparator.GT, 90.0, clearThreshold = 80.0, forSec = 5, clearSec = 20, severity = Severity.WARN),
    AlertRule(2, "mem.pressure.pct", "Memory pressure above 40 %", Comparator.GT, 40.0, clearThreshold = 30.0, forSec = 5, clearSec = 30, severity = Severity.WARN),
    AlertRule(3, "cpu.temp.pkg.c", "CPU temperature above 90 °C", Comparator.GT, 90.0, clearThreshold = 84.0, forSec = 3, clearSec = 30, severity = Severity.CRITICAL),
    AlertRule(4, "power.battery.pct", "Battery below 15 %", Comparator.LT, 15.0, clearThreshold = 20.0, forSec = 5, clearSec = 60, severity = Severity.WARN),
    AlertRule(5, "vol.root.used.pct", "Root volume above 90 %", Comparator.GT, 90.0, clearThreshold = 85.0, forSec = 5, clearSec = 60, severity = Severity.WARN)
)

/**
 * Hysteresis-aware evaluator. A rule must hold for `forSec` before firing and stay clear for
 * `clearSec` before clearing; without that, a value hovering on the threshold produces a storm of
 * notifications. Quiet hours suppress *firing* but never hide the active state.
 */
class AlertEngine(private val rules: List<AlertRule>) {

    private class State {
        var conditionSince: Long? = null
        var clearSince: Long? = null
        var event: AlertEvent? = null
    }

    private val states = HashMap<Long, State>()
    private val history = ArrayDeque<AlertEvent>()

    fun evaluate(snapshot: Snapshot, nowMs: Long): List<AlertEvent> {
        val changed = ArrayList<AlertEvent>()
        for (rule in rules) {
            if (!rule.enabled) continue
            val value = snapshot.value(rule.seriesKey) ?: continue
            val state = states.getOrPut(rule.id) { State() }
            val violated = test(rule, value)
            val active = state.event?.active == true

            if (!active && violated) {
                val since = state.conditionSince ?: nowMs.also { state.conditionSince = it }
                if ((nowMs - since) / 1000.0 >= rule.forSec && !isQuiet(rule, nowMs)) {
                    val ev = AlertEvent(rule.id, rule.label, rule.severity, nowMs, value, value)
                    state.event = ev
                    state.clearSince = null
                    history.addFirst(ev)
                    if (history.size > 100) history.removeLast()
                    changed += ev
                }
            } else if (!active && !violated) {
                state.conditionSince = null
            }

            if (active && !violated) {
                val since = state.clearSince ?: nowMs.also { state.clearSince = it }
                if ((nowMs - since) / 1000.0 >= rule.clearSec) {
                    val ev = state.event!!.copy(clearedAtMs = nowMs)
                    state.event = ev
                    state.clearSince = null
                    state.conditionSince = null
                    replaceHistory(ev)
                    changed += ev
                }
            } else if (active) {
                state.clearSince = null
                val ev = state.event!!
                state.event = ev.copy(current = value, peak = peak(rule, ev.peak, value))
                replaceHistory(state.event!!)
            }
        }
        return changed
    }

    fun activeEvents(): List<AlertEvent> = states.values.mapNotNull { it.event }.filter { it.active }

    fun recent(): List<AlertEvent> = history.toList()

    fun acknowledge(ruleId: Long) {
        val s = states[ruleId] ?: return
        val e = s.event ?: return
        s.event = e.copy(acknowledged = true)
        replaceHistory(s.event!!)
    }

    private fun replaceHistory(event: AlertEvent) {
        val idx = history.indexOfFirst { it.ruleId == event.ruleId && it.firedAtMs == event.firedAtMs }
        if (idx >= 0) history[idx] = event
    }

    private fun peak(rule: AlertRule, previous: Double, value: Double): Double =
        if (rule.comparator == Comparator.LT) minOf(previous, value) else maxOf(previous, value)

    private fun test(rule: AlertRule, value: Double): Boolean {
        val clear = rule.clearThreshold
        return when (rule.comparator) {
            Comparator.GT -> if (clear != null) value > rule.threshold || (value > clear && states[rule.id]?.event?.active == true) else value > rule.threshold
            Comparator.LT -> if (clear != null) value < rule.threshold || (value < clear && states[rule.id]?.event?.active == true) else value < rule.threshold
            Comparator.OUTSIDE -> value < rule.threshold || value > (clear ?: rule.threshold)
        }
    }

    private fun isQuiet(rule: AlertRule, nowMs: Long): Boolean {
        val from = rule.quietFromMinute ?: return false
        val to = rule.quietToMinute ?: return false
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val minute = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        return if (from <= to) minute in from until to else minute >= from || minute < to
    }

    companion object {
        /** Defaults from pulse-08 S13. Thresholds are deliberately conservative. */
        fun defaults(): List<AlertRule> = listOf(
            AlertRule(1, "cpu.total.pct", "CPU sustained above 92 %", Comparator.GT, 92.0, 85.0, 10, 30, Severity.WARN),
            AlertRule(2, "mem.used.bytes", "Memory above 92 %", Comparator.GT, 0.92, 0.88, 5, 30, Severity.WARN),
            AlertRule(3, "mem.pressure.pct", "Memory pressure critical", Comparator.GT, 60.0, 40.0, 5, 30, Severity.CRITICAL),
            AlertRule(4, "power.battery.pct", "Battery below 15 %", Comparator.LT, 15.0, 20.0, 2, 60, Severity.WARN),
            AlertRule(5, "thermal.throttle.active", "Thermal throttling", Comparator.GT, 0.5, 0.5, 3, 20, Severity.CRITICAL),
            AlertRule(6, "mem.swap.rate", "Swap thrashing", Comparator.GT, 20_000_000.0, 5_000_000.0, 5, 30, Severity.WARN),
            AlertRule(7, "cpu.temp.pkg.c", "CPU above 95 °C", Comparator.GT, 95.0, 88.0, 5, 30, Severity.CRITICAL)
        )
    }
}
