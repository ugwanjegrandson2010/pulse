package dev.pulse.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.pulse.core.chart.AxisMath

/**
 * The live sparkline.
 *
 * Axis bounds come from the shared [AxisMath.nice] so a Pulse chart's ticks look the same on a
 * phone and on a desktop, and so a flat series does not get stretched to a dramatic-looking
 * wobble: `nice()` pads a zero-width range by 10 % of its magnitude instead of by nothing.
 *
 * Gaps (null samples) break the path rather than being drawn as zero — a dropped reading must
 * look like a hole, not like a machine that suddenly went idle.
 */
@Composable
fun Sparkline(
    values: List<Double?>,
    modifier: Modifier = Modifier,
    line: Color = Color(0xFF56C8FC),
    fill: Boolean = true,
    includeZero: Boolean = false
) {
    Canvas(modifier = modifier) {
        if (values.isEmpty()) return@Canvas

        val present = values.filterNotNull()
        if (present.isEmpty()) return@Canvas

        val lo = present.min()
        val hi = present.max()
        val axis = AxisMath.nice(lo, hi, targetTicks = 4, includeZero = includeZero)
        val span = if (axis.span <= 0) 1.0 else axis.span

        val stepX = if (values.size < 2) 0f else size.width / (values.size - 1)
        val padY = size.height * 0.08f

        fun yOf(v: Double): Float {
            val frac = ((v - axis.min) / span).coerceIn(0.0, 1.0).toFloat()
            return (size.height - padY) - frac * (size.height - 2 * padY)
        }

        var open = false
        val linePath = Path()
        val areaPath = Path()
        var areaOpen = false

        values.forEachIndexed { i, v ->
            if (v == null || !v.isFinite()) {
                open = false
                areaOpen = false
                return@forEachIndexed
            }
            val x = i * stepX
            val y = yOf(v)
            if (!open) {
                linePath.moveTo(x, y)
                open = true
            } else {
                linePath.lineTo(x, y)
            }
            if (fill) {
                if (!areaOpen) {
                    areaPath.moveTo(x, size.height)
                    areaPath.lineTo(x, y)
                    areaOpen = true
                } else {
                    areaPath.lineTo(x, y)
                }
            }
        }

        if (fill && areaOpen) {
            // Close along the baseline at the x of the last non-null sample.
            var lastIdx = values.indexOfLast { it != null }
            if (lastIdx >= 0) {
                areaPath.lineTo(lastIdx * stepX, size.height)
                areaPath.close()
                drawPath(
                    areaPath,
                    Brush.verticalGradient(
                        colors = listOf(line.copy(alpha = 0.30f), line.copy(alpha = 0.02f)),
                        startY = 0f,
                        endY = size.height
                    )
                )
            }
        }

        drawPath(
            linePath,
            line,
            style = Stroke(
                width = (size.height * 0.035f).coerceAtLeast(2f),
                cap = StrokeCap.Round
            )
        )

        // A single dot on the newest point: reads as "this is now" without a legend.
        val lastIdx = values.indexOfLast { it != null }
        if (lastIdx >= 0) {
            values[lastIdx]?.let { v ->
                drawCircle(line, radius = size.height * 0.045f + 1.5f, center = Offset(lastIdx * stepX, yOf(v)))
            }
        }
    }
}

/** A grid-only chart area with no data (used while a series is unavailable). */
@Composable
fun EmptyChart(modifier: Modifier = Modifier, tint: Color = Color(0x3356C8FC)) {
    Canvas(modifier = modifier) {
        val rows = 4
        for (i in 0..rows) {
            val y = size.height * i / rows
            drawLine(tint, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
    }
}
