package dev.pulse.core.chart

import dev.pulse.core.metrics.SeriesHistory
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** A point in chart space (already projected to pixels by the UI). */
data class ChartPoint(val x: Float, val y: Float)

/** Screen-independent axis ticks. */
data class Axis(val min: Double, val max: Double, val ticks: List<Double>) {
    val span: Double get() = max - min

    fun fraction(value: Double): Double =
        if (span <= 0) 0.0 else ((value - min) / span).coerceIn(0.0, 1.0)
}

object AxisMath {

    /** "Nice" bounds and ticks using 1/2/5 x 10^n, as required by pulse-09 §8. */
    fun nice(min: Double, max: Double, targetTicks: Int = 5, includeZero: Boolean = false): Axis {
        var lo = if (min.isFinite()) min else 0.0
        var hi = if (max.isFinite()) max else 1.0
        if (includeZero) {
            lo = minOf(lo, 0.0)
            hi = maxOf(hi, 0.0)
        }
        if (hi - lo < 1e-9) {
            val pad = if (abs(hi) < 1e-9) 1.0 else abs(hi) * 0.1
            lo -= pad; hi += pad
        }
        val rawStep = (hi - lo) / targetTicks.coerceAtLeast(2)
        val magnitude = 10.0.pow(floor(log10(rawStep)))
        val residual = rawStep / magnitude
        val niceResidual = when {
            residual <= 1.0 -> 1.0
            residual <= 2.0 -> 2.0
            residual <= 2.5 -> 2.5
            residual <= 5.0 -> 5.0
            else -> 10.0
        }
        val step = niceResidual * magnitude
        val niceMin = floor(lo / step) * step
        val niceMax = ceil(hi / step) * step
        val ticks = ArrayList<Double>()
        var t = niceMin
        var guard = 0
        while (t <= niceMax + step * 1e-6 && guard < 64) {
            ticks += t
            t += step
            guard++
        }
        return Axis(niceMin, niceMax, ticks)
    }

    /** Percentage axis pinned to 0..100 (or 0..max) so a 2 % line does not look like a cliff. */
    fun percent(maxValue: Double = 100.0): Axis {
        val hi = when {
            maxValue <= 25 -> 25.0
            maxValue <= 50 -> 50.0
            maxValue <= 100 -> 100.0
            else -> ceil(maxValue / 25.0) * 25.0
        }
        return Axis(0.0, hi, (0..4).map { hi * it / 4.0 })
    }
}

object ChartGeometry {

    /**
     * Project points into pixel space and split them into drawable segments. A null value or a
     * time gap longer than [maxGapMs] starts a new segment: the chart must never interpolate
     * across missing samples.
     */
    fun segments(
        points: List<SeriesHistory.Point>,
        xOf: (Long) -> Float,
        yOf: (Double) -> Float,
        maxGapMs: Long
    ): List<List<ChartPoint>> {
        val out = ArrayList<List<ChartPoint>>()
        var current = ArrayList<ChartPoint>()
        var prevTs = Long.MIN_VALUE
        for (p in points) {
            val v = p.value
            if (v == null || !v.isFinite()) {
                if (current.size > 0) out += current
                current = ArrayList()
                prevTs = p.atMs
                continue
            }
            val gap = prevTs != Long.MIN_VALUE && p.atMs - prevTs > maxGapMs
            if (gap && current.size > 0) {
                out += current
                current = ArrayList()
            }
            current += ChartPoint(xOf(p.atMs), yOf(v))
            prevTs = p.atMs
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** Nearest sample index for a crosshair, or null when the range has no data. */
    fun nearest(points: List<SeriesHistory.Point>, atMs: Long): SeriesHistory.Point? {
        if (points.isEmpty()) return null
        var best: SeriesHistory.Point? = null
        var bestDelta = Long.MAX_VALUE
        for (p in points) {
            val d = abs(p.atMs - atMs)
            if (d < bestDelta) { bestDelta = d; best = p }
        }
        return best
    }

    /** Format a tick using the series unit. Kept here so axis labels never disagree with cards. */
    fun tickLabel(value: Double, format: (Double) -> String): String = format(value)
}

/** Range presets from pulse-08 S11. */
enum class TimeRange(val label: String, val seconds: Long, val preferredRes: Int) {
    FIVE_MIN("5m", 300, 10),
    ONE_HOUR("1h", 3_600, 10),
    ONE_DAY("24h", 86_400, 60),
    SEVEN_DAYS("7d", 7 * 86_400, 900),
    THIRTY_DAYS("30d", 30 * 86_400, 900),
    NINETY_DAYS("90d", 90 * 86_400, 900);

    companion object {
        fun forSpan(spanSec: Long): TimeRange = entries.minByOrNull { abs(it.seconds - spanSec) } ?: ONE_HOUR
    }
}
