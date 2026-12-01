package dev.pulse.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pulse's own icon set, drawn rather than imported.
 *
 * Material's extended icon pack would cost several megabytes of dex this build cannot afford
 * (there is no R8 pass, see app/build.gradle.kts), and the core pack has no icon for half these
 * destinations. Drawing them keeps one visual language across the app: a 2-unit stroke with round
 * caps, matched to the launcher waveform, so a tab bar never shows glyphs from three styles.
 */
enum class IconKind { Pulse, Bars, Layers, Chip, History, Alert, Tune, Shield, Bell, Storage, Battery, Cpu, Network }

@Composable
fun PulseIcon(
    kind: IconKind,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    strokeWidth: Dp = 2.dp
) {
    Canvas(modifier = modifier) {
        val sw = strokeWidth.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height

        fun line(a: Offset, b: Offset) = drawLine(tint, a, b, strokeWidth = sw, cap = StrokeCap.Round)

        fun pathOf(pts: List<Offset>): Path = Path().apply {
            val first = pts.firstOrNull() ?: return@apply
            moveTo(first.x, first.y)
            for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
        }

        when (kind) {
            IconKind.Pulse -> drawPath(
                pathOf(listOf(
                    Offset(0.08f * w, 0.55f * h), Offset(0.30f * w, 0.55f * h),
                    Offset(0.40f * w, 0.22f * h), Offset(0.52f * w, 0.80f * h),
                    Offset(0.63f * w, 0.35f * h), Offset(0.74f * w, 0.55f * h),
                    Offset(0.94f * w, 0.55f * h)
                )), tint, style = stroke
            )

            IconKind.Bars -> {
                val base = 0.88f * h
                val bars = listOf(0.35f, 0.62f, 0.45f, 0.80f)
                bars.forEachIndexed { i, frac ->
                    val x = (0.20f + i * 0.20f) * w
                    line(Offset(x, base), Offset(x, base - frac * h * 0.75f))
                }
                line(Offset(0.08f * w, base), Offset(0.94f * w, base))
            }

            IconKind.Layers -> {
                // Three stacked "app" plates, offset — the process list.
                val bw = 0.74f * w
                val bh = 0.30f * h
                val x0 = 0.13f * w
                listOf(0.10f, 0.34f, 0.58f).forEach { fy ->
                    drawRoundRectPath(x0 + 0.06f * w * fy * 4f, h * fy, bw, bh).let { p ->
                        drawPath(p, tint, style = stroke)
                    }
                }
            }

            IconKind.Chip -> {
                val x = 0.28f * w
                val y = 0.28f * h
                val s = 0.44f * w
                drawRoundRectPath(x, y, s, s).let { drawPath(it, tint, style = stroke) }
                val pins = listOf(0.40f, 0.50f, 0.60f)
                pins.forEach { f ->
                    line(Offset(f * w, y), Offset(f * w, y - 0.14f * h))
                    line(Offset(f * w, y + s), Offset(f * w, y + s + 0.14f * h))
                    line(Offset(x, f * h), Offset(x - 0.14f * w, f * h))
                    line(Offset(x + s, f * h), Offset(x + s + 0.14f * w, f * h))
                }
            }

            IconKind.History -> {
                val r = 0.36f * minOf(w, h) / 2f + 0.18f * minOf(w, h)
                val c = Offset(0.5f * w, 0.5f * h)
                drawArc(
                    color = tint, startAngle = -90f, sweepAngle = 300f, useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r), size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
                    style = stroke
                )
                line(c, Offset(c.x, c.y - r * 0.55f))
                line(c, Offset(c.x + r * 0.45f, c.y + r * 0.18f))
            }

            IconKind.Alert -> {
                val tri = Path().apply {
                    moveTo(0.5f * w, 0.14f * h)
                    lineTo(0.86f * w, 0.84f * h)
                    lineTo(0.14f * w, 0.84f * h)
                    close()
                }
                drawPath(tri, tint, style = stroke)
                line(Offset(0.5f * w, 0.40f * h), Offset(0.5f * w, 0.62f * h))
                drawCircle(tint, radius = sw * 0.6f, center = Offset(0.5f * w, 0.72f * h))
            }

            IconKind.Tune -> {
                val rows = listOf(0.30f, 0.50f, 0.70f)
                val knobs = listOf(0.38f, 0.66f, 0.52f)
                rows.forEachIndexed { i, fy ->
                    line(Offset(0.10f * w, fy * h), Offset(0.90f * w, fy * h))
                    drawCircle(tint, radius = sw * 1.5f, center = Offset(knobs[i] * w, fy * h))
                }
            }

            IconKind.Shield -> {
                val p = Path().apply {
                    moveTo(0.5f * w, 0.10f * h)
                    lineTo(0.86f * w, 0.26f * h)
                    lineTo(0.86f * w, 0.56f * h)
                    cubicTo(0.86f * w, 0.78f * h, 0.68f * w, 0.88f * h, 0.5f * w, 0.94f * h)
                    cubicTo(0.32f * w, 0.88f * h, 0.14f * w, 0.78f * h, 0.14f * w, 0.56f * h)
                    lineTo(0.14f * w, 0.26f * h)
                    close()
                }
                drawPath(p, tint, style = stroke)
                line(Offset(0.34f * w, 0.50f * h), Offset(0.47f * w, 0.63f * h))
                line(Offset(0.47f * w, 0.63f * h), Offset(0.68f * w, 0.36f * h))
            }

            IconKind.Bell -> {
                val p = Path().apply {
                    moveTo(0.24f * w, 0.66f * h)
                    cubicTo(0.24f * w, 0.34f * h, 0.34f * w, 0.22f * h, 0.50f * w, 0.22f * h)
                    cubicTo(0.66f * w, 0.22f * h, 0.76f * w, 0.34f * h, 0.76f * w, 0.66f * h)
                    lineTo(0.84f * w, 0.76f * h)
                    lineTo(0.16f * w, 0.76f * h)
                    close()
                }
                drawPath(p, tint, style = stroke)
                line(Offset(0.42f * w, 0.84f * h), Offset(0.58f * w, 0.84f * h))
            }

            IconKind.Storage -> {
                drawOval(tint, topLeft = Offset(0.14f * w, 0.16f * h), size = androidx.compose.ui.geometry.Size(0.72f * w, 0.26f * h), style = stroke)
                val left = 0.14f * w
                val right = 0.86f * w
                val top = 0.16f * h
                line(Offset(left, top + 0.13f * h), Offset(left, 0.74f * h))
                line(Offset(right, top + 0.13f * h), Offset(right, 0.74f * h))
                drawArc(tint, 0f, 180f, false, Offset(left, 0.74f * h - 0.13f * h), androidx.compose.ui.geometry.Size(0.72f * w, 0.26f * h), style = stroke)
                drawCircle(tint, sw * 0.7f, Offset(0.5f * w, 0.46f * h))
            }

            IconKind.Battery -> {
                drawRoundRectPath(0.12f * w, 0.30f * h, 0.68f * w, 0.40f * h).let { drawPath(it, tint, style = stroke) }
                line(Offset(0.84f * w, 0.42f * h), Offset(0.84f * w, 0.58f * h))
                drawRect(tint, topLeft = Offset(0.17f * w, 0.35f * h), size = androidx.compose.ui.geometry.Size(0.28f * w, 0.30f * h))
            }

            IconKind.Cpu -> drawPath(
                pathOf(listOf(
                    Offset(0.30f * w, 0.30f * h), Offset(0.70f * w, 0.30f * h),
                    Offset(0.70f * w, 0.70f * h), Offset(0.30f * w, 0.70f * h)
                )).apply { close() }, tint, style = stroke
            )

            IconKind.Network -> {
                // Three arcs: broadcast, the way a signal is drawn everywhere else.
                listOf(0.24f, 0.50f, 0.76f).forEachIndexed { i, r ->
                    drawArc(
                        color = tint, startAngle = -140f, sweepAngle = 100f, useCenter = false,
                        topLeft = Offset(0.5f * w - r * w, 0.86f * h - r * w),
                        size = androidx.compose.ui.geometry.Size(2 * r * w, 2 * r * w),
                        style = stroke
                    )
                }
                drawCircle(tint, sw * 0.8f, Offset(0.5f * w, 0.84f * h))
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRoundRectPath(
    x: Float, y: Float, w: Float, h: Float
): Path = Path().apply {
    addRoundRect(
        androidx.compose.ui.geometry.RoundRect(
            left = x, top = y, right = x + w, bottom = y + h,
            radiusX = h * 0.18f, radiusY = h * 0.18f
        )
    )
}
