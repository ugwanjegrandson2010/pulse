package dev.pulse.core.metrics

import kotlin.math.floor

/** One aggregated bucket, the atom of persisted history. */
data class Bucket(
    val startSec: Long,
    val count: Int,
    val avg: Double,
    val min: Double,
    val max: Double
)

/** A columnar chunk: up to 256 buckets of one series at one resolution. */
class Chunk(
    val origin: String,
    val series: String,
    val resSec: Int,
    val startTs: Long,
    val avg: FloatArray,
    val min: FloatArray,
    val max: FloatArray
) {
    val count: Int get() = avg.size
    val endTs: Long get() = startTs + count.toLong() * resSec
}

interface ChunkSink {
    fun write(chunk: Chunk)
}

/**
 * Aggregates 1 Hz readings into the retention pyramid from pulse-07:
 * 1 s ring -> 10 s (24 h) -> 60 s (7 d) -> 900 s (90 d).
 *
 * Aggregation is weighted by sample count so a 60 s bucket built from five 10 s buckets is not
 * biased by buckets that contained gaps.
 */
class RollupPipeline(
    private val origin: String,
    private val sink: ChunkSink,
    levels: List<Int> = listOf(10, 60, 900)
) {
    private val stages: List<Stage> = levels.map { Stage(it, origin) }

    init {
        require(levels.isNotEmpty())
        require(levels.zipWithNext().all { (a, b) -> b % a == 0 }) { "resolutions must divide" }
        for (i in 0 until stages.lastIndex) {
            stages[i].downstream = stages[i + 1]
        }
        // Every resolution is persisted: the 24 h view is served by 10 s chunks, so only sending
        // the last stage to the sink would silently drop the finest tier.
        for (s in stages) s.sink = sink
    }

    val resolutions: List<Int> get() = stages.map { it.resSec }

    fun accept(series: String, atSec: Long, value: Double?) {
        if (value == null || !value.isFinite()) return
        stages.first().accept(series, atSec, value, 1)
    }

    /** Flush all open buckets and partial chunks. Called on shutdown and before export. */
    fun flush(nowSec: Long) {
        for (s in stages) {
            s.flush(nowSec)
            s.emitAllChunks()
        }
    }

    private class Acc {
        var count = 0
        var sum = 0.0
        var min = Double.POSITIVE_INFINITY
        var max = Double.NEGATIVE_INFINITY

        fun add(v: Double, weight: Int) {
            count += weight
            sum += v * weight
            if (v < min) min = v
            if (v > max) max = v
        }

        fun addBucket(b: Bucket) {
            count += b.count
            sum += b.avg * b.count
            if (b.min < min) min = b.min
            if (b.max > max) max = b.max
        }

        fun toBucket(start: Long): Bucket? =
            if (count == 0) null else Bucket(start, count, sum / count, min, max)
    }

    private class Stage(val resSec: Int, val origin: String) {
        var downstream: Stage? = null
        var sink: ChunkSink? = null
        private var currentStart = Long.MIN_VALUE
        private val accs = LinkedHashMap<String, Acc>()
        private val chunkStartBySeries = HashMap<String, Long>()
        private val chunkAvgs = HashMap<String, ArrayList<Float>>()
        private val chunkMins = HashMap<String, ArrayList<Float>>()
        private val chunkMaxs = HashMap<String, ArrayList<Float>>()
        /** How many slots of each series the sink has already been given. */
        private val emittedSize = HashMap<String, Int>()

        fun accept(series: String, atSec: Long, value: Double, weight: Int) {
            val slot = floor(atSec.toDouble() / resSec).toLong() * resSec
            if (currentStart == Long.MIN_VALUE) currentStart = slot
            if (slot < currentStart) return                        // late sample: cannot rewrite a closed bucket
            while (slot > currentStart) {
                closeCurrent()
                currentStart += resSec
            }
            val acc = accs.getOrPut(series) { Acc() }
            acc.add(value, weight)
        }

        fun flush(nowSec: Long) {
            val slot = floor(nowSec.toDouble() / resSec).toLong() * resSec
            while (currentStart != Long.MIN_VALUE && currentStart < slot) {
                closeCurrent()
                currentStart += resSec
            }
            currentStart = slot
        }

        private fun closeCurrent() {
            if (currentStart == Long.MIN_VALUE) return
            val start = currentStart
            for ((series, acc) in accs) {
                val bucket = acc.toBucket(start) ?: continue
                appendToChunk(series, bucket)
                downstream?.accept(series, start, bucket.avg, bucket.count)
            }
            accs.clear()
        }

        /**
         * Appends a bucket to the 256-wide column of its chunk. The bucket keeps its own index
         * inside the epoch-aligned window, and the slots before it are filled with NaN: a chunk
         * opened at 12:03 for a window that began at 10:00 must not claim its first sample sits
         * at 10:00, or every point it holds is read back four hours early. Readers skip the NaN
         * padding, and the segment codec carries it across devices unchanged.
         */
        private fun appendToChunk(series: String, b: Bucket) {
            val window = resSec.toLong() * 256
            val chunkStart = floor(b.startSec.toDouble() / window).toLong() * window
            val known = chunkStartBySeries[series]
            if (known == null) {
                chunkStartBySeries[series] = chunkStart
                chunkAvgs[series] = ArrayList(256)
                chunkMins[series] = ArrayList(256)
                chunkMaxs[series] = ArrayList(256)
            } else if (known != chunkStart) {
                emit(series, known)
                chunkStartBySeries[series] = chunkStart
                chunkAvgs[series] = ArrayList(256)
                chunkMins[series] = ArrayList(256)
                chunkMaxs[series] = ArrayList(256)
                emittedSize.remove(series)
            }
            val index = ((b.startSec - chunkStart) / resSec).toInt()
            val avgs = chunkAvgs.getValue(series)
            val mins = chunkMins.getValue(series)
            val maxs = chunkMaxs.getValue(series)
            while (avgs.size < index) {
                avgs += Float.NaN; mins += Float.NaN; maxs += Float.NaN
            }
            if (index < avgs.size) {
                avgs[index] = b.avg.toFloat()
                mins[index] = b.min.toFloat()
                maxs[index] = b.max.toFloat()
            } else {
                avgs += b.avg.toFloat()
                mins += b.min.toFloat()
                maxs += b.max.toFloat()
            }
            if (avgs.size == 256) emit(series, chunkStart)
        }

        fun emitAllChunks() {
            for ((series, start) in chunkStartBySeries.toList()) emit(series, start)
        }

        /**
         * Writes the whole column accumulated so far and leaves it in place. Clearing here would
         * make every mid-run flush destructive: the store upserts by `(origin, series, res, start)`
         * and replaces the row when the incoming count is not smaller, so the next flush would
         * overwrite a chunk holding an hour of buckets with a column that only starts at the bucket
         * written after the previous flush — history would silently rewind to the last flush. The
         * sink therefore receives a growing column and the row is replaced by a superset each time;
         * `emittedSize` keeps unchanged flushes from rewriting the same bytes.
         */
        private fun emit(series: String, start: Long) {
            val avgs = chunkAvgs[series] ?: return
            if (avgs.isEmpty()) return
            if (avgs.size <= (emittedSize[series] ?: 0)) return
            val mins = chunkMins.getValue(series)
            val maxs = chunkMaxs.getValue(series)
            sink?.write(
                Chunk(
                    origin, series, resSec, start,
                    avgs.toFloatArray(), mins.toFloatArray(), maxs.toFloatArray()
                )
            )
            emittedSize[series] = avgs.size
        }
    }
}

/** Aggregate rows arriving from the database into visualization points. */
object BucketMath {
    fun toPoints(buckets: List<Bucket>): List<HistoryPoint> =
        buckets.map { HistoryPoint(it.startSec, it.avg, it.min, it.max, it.count) }

    fun weightedAverage(buckets: List<Bucket>): Double {
        var sum = 0.0
        var n = 0
        for (b in buckets) {
            sum += b.avg * b.count
            n += b.count
        }
        return if (n == 0) Double.NaN else sum / n
    }

    /** Linear slope per hour over the buckets, used by the disk-fill projection. */
    fun slopePerHour(buckets: List<Bucket>): Double {
        val pts = buckets.filter { it.count > 0 }
        if (pts.size < 2) return 0.0
        val n = pts.size.toDouble()
        val meanX = pts.sumOf { it.startSec.toDouble() } / n
        val meanY = pts.sumOf { it.avg } / n
        var num = 0.0
        var den = 0.0
        for (p in pts) {
            val dx = p.startSec - meanX
            num += dx * (p.avg - meanY)
            den += dx * dx
        }
        if (den == 0.0) return 0.0
        return num / den * 3600.0
    }
}

data class HistoryPoint(
    val atSec: Long,
    val avg: Double,
    val min: Double,
    val max: Double,
    val count: Int
)
