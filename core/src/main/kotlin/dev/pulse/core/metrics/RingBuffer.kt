package dev.pulse.core.metrics

import kotlin.math.ceil

/**
 * Fixed-capacity ring of samples for one series. A missing sample is stored as NaN so a gap stays
 * a gap: charts break the line instead of drawing a straight segment through missing data.
 *
 * Not thread-safe by design. The sampler writes from one thread and the UI reads an immutable
 * [dev.pulse.core.model.Snapshot] plus copies of history through [copySince].
 */
class RingBuffer(val capacity: Int = 4096) {

    private val timestamps = LongArray(capacity)
    private val values = FloatArray(capacity)
    private var head = 0
    private var size = 0

    init {
        require(capacity > 1) { "capacity must be > 1" }
        values.fill(Float.NaN)
    }

    val count: Int get() = size

    fun clear() {
        head = 0
        size = 0
        values.fill(Float.NaN)
    }

    fun append(atMs: Long, value: Double?) {
        val v = if (value != null && value.isFinite()) value.toFloat() else Float.NaN
        if (size == capacity) {
            timestamps[head] = atMs
            values[head] = v
            head = (head + 1) % capacity
        } else {
            val idx = (head + size) % capacity
            timestamps[idx] = atMs
            values[idx] = v
            size++
        }
    }

    fun lastTimestamp(): Long? = if (size == 0) null else timestamps[(head + size - 1) % capacity]

    fun lastValue(): Double? {
        if (size == 0) return null
        val v = values[(head + size - 1) % capacity]
        return if (v.isNaN()) null else v.toDouble()
    }

    /** Index in storage order, 0 = oldest. */
    fun timestampAt(i: Int): Long = timestamps[(head + i) % capacity]

    fun valueAt(i: Int): Double? {
        val v = values[(head + i) % capacity]
        return if (v.isNaN()) null else v.toDouble()
    }

    fun copySince(fromMs: Long): SeriesHistory {
        val ts = ArrayList<Long>(size)
        val vs = ArrayList<Double?>(size)
        for (i in 0 until size) {
            val t = timestampAt(i)
            if (t >= fromMs) {
                ts += t
                vs += valueAt(i)
            }
        }
        return SeriesHistory(ts.toLongArray(), vs.toTypedArray(), capacity)
    }

    fun copyAll(): SeriesHistory = if (size == 0) {
        SeriesHistory(LongArray(0), emptyArray(), capacity)
    } else {
        copySince(Long.MIN_VALUE)
    }

    /** Min/avg/max over the retained window, ignoring gaps. */
    fun stats(fromMs: Long = Long.MIN_VALUE): SeriesStats {
        var n = 0
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var sum = 0.0
        var last: Double? = null
        var firstTs = 0L
        var lastTs = 0L
        for (i in 0 until size) {
            val t = timestampAt(i)
            if (t < fromMs) continue
            val v = valueAt(i)
            if (t == 0L && firstTs == 0L) firstTs = t
            lastTs = t
            if (v != null) {
                if (n == 0) firstTs = t
                n++
                sum += v
                if (v < min) min = v
                if (v > max) max = v
                last = v
            }
        }
        return if (n == 0) SeriesStats.EMPTY
        else SeriesStats(n, min, max, sum / n, last, firstTs, lastTs)
    }
}

data class SeriesStats(
    val count: Int,
    val min: Double,
    val max: Double,
    val avg: Double,
    val last: Double?,
    val firstTs: Long,
    val lastTs: Long
) {
    val spanMs: Long get() = (lastTs - firstTs).coerceAtLeast(0)
    companion object {
        val EMPTY = SeriesStats(0, Double.NaN, Double.NaN, Double.NaN, null, 0, 0)
        fun single(v: Double, at: Long) = SeriesStats(1, v, v, v, v, at, at)
    }
}

/** Immutable snapshot of a ring, safe to hand to a UI thread. */
class SeriesHistory(
    val timestamps: LongArray,
    val values: Array<Double?>,
    val capacity: Int
) {
    val size: Int get() = timestamps.size
    val isEmpty: Boolean get() = timestamps.isEmpty()

    val last: Double? get() = values.lastOrNull { it != null }

    fun valueRange(): ClosedFloatingPointRange<Double>? {
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY
        var any = false
        for (v in values) {
            if (v == null) continue
            any = true
            if (v < min) min = v
            if (v > max) max = v
        }
        return if (!any) null else min..max
    }

    /** Downsample to at most [target] points; keeps the last point and each bucket's extremes. */
    fun downsample(target: Int = 240): List<Point> {
        if (size == 0) return emptyList()
        if (size <= target) return mapIndexed { i, t, v -> Point(t, v) }
        val out = ArrayList<Point>(target * 2)
        val bucket = ceil(size.toDouble() / target).toInt().coerceAtLeast(1)
        var i = 0
        while (i < size) {
            val end = (i + bucket).coerceAtMost(size)
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY
            var minI = -1
            var maxI = -1
            var any = false
            for (j in i until end) {
                val v = values[j] ?: continue
                any = true
                if (v < minV) { minV = v; minI = j }
                if (v > maxV) { maxV = v; maxI = j }
            }
            if (any) {
                val first = if (minI <= maxI) minI else maxI
                val second = if (minI <= maxI) maxI else minI
                out += Point(timestamps[first], values[first])
                if (second != first) out += Point(timestamps[second], values[second])
            }
            i = end
        }
        return out
    }

    fun downsampleAvg(target: Int = 240): List<Point> {
        if (size <= target) return mapIndexed { i, t, v -> Point(t, v) }
        val out = ArrayList<Point>(target + 2)
        val bucket = ceil(size.toDouble() / target).toInt()
        var i = 0
        while (i < size) {
            val end = (i + bucket).coerceAtMost(size)
            var sum = 0.0
            var n = 0
            var lastTs = timestamps[i]
            for (j in i until end) {
                lastTs = timestamps[j]
                val v = values[j] ?: continue
                sum += v
                n++
            }
            out += Point(lastTs, if (n == 0) null else sum / n)
            i = end
        }
        return out
    }

    private inline fun mapIndexed(f: (Int, Long, Double?) -> Point): List<Point> =
        List(size) { f(it, timestamps[it], values[it]) }

    data class Point(val atMs: Long, val value: Double?)
}
