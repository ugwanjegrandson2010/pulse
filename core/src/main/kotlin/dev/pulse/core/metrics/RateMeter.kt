package dev.pulse.core.metrics

/**
 * Converts monotonic OS counters into per-second rates.
 *
 * OS counters reset when a NIC is recreated or a process restarts, so a decrease is not a
 * negative rate: it is a reset, and the honest answer for that tick is zero. A long gap is also
 * not a huge spike — if more than [maxGapMs] passed, the delta is attributed to one nominal
 * interval so a sleeping laptop does not report gigabytes per second on wake.
 */
class RateMeter(
    private val maxGapMs: Long = 15_000,
    private val smoothing: Double = 0.35
) {
    private class State(var value: Double, var atMs: Long, var rate: Double, var primed: Boolean)

    private val states = HashMap<String, State>()

    fun reset(key: String) {
        states.remove(key)
    }

    fun resetAll() {
        states.clear()
    }

    /**
     * Feed a raw counter value. Returns the rate in units per second, or null on the first
     * observation (no rate can exist yet). Never returns a negative or non-finite number.
     */
    fun update(key: String, counter: Double, nowMs: Long): Double? {
        if (!counter.isFinite() || counter < 0) return last(key)
        val s = states[key]
        if (s == null) {
            states[key] = State(counter, nowMs, 0.0, false)
            return null
        }
        val elapsed = nowMs - s.atMs
        if (elapsed <= 0) {
            s.value = counter
            return if (s.primed) s.rate else null
        }
        val delta = counter - s.value
        s.value = counter
        s.atMs = nowMs
        val computed = when {
            delta < 0 -> 0.0                       // counter reset
            elapsed > maxGapMs -> delta / (maxGapMs / 1000.0)
            else -> delta / (elapsed / 1000.0)
        }
        s.rate = if (!s.primed) computed else s.rate + smoothing * (computed - s.rate)
        s.primed = true
        return s.rate
    }

    fun last(key: String): Double? = states[key]?.takeIf { it.primed }?.rate

    fun ageMs(key: String, nowMs: Long): Long? = states[key]?.let { nowMs - it.atMs }
}
