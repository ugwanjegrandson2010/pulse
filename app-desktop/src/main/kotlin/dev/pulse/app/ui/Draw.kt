package dev.pulse.app.ui

import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Float rectangle; the whole UI lays out in floats and only rounds at paint time. */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val cx: Float get() = x + w / 2
    val cy: Float get() = y + h / 2

    fun inset(dx: Float, dy: Float = dx): Box = Box(x + dx, y + dy, (w - dx * 2).coerceAtLeast(0f), (h - dy * 2).coerceAtLeast(0f))
    fun inset(l: Float, t: Float, r: Float, b: Float): Box = Box(x + l, y + t, (w - l - r).coerceAtLeast(0f), (h - t - b).coerceAtLeast(0f))
    fun withHeight(hh: Float): Box = Box(x, y, w, hh)
    fun offset(dx: Float, dy: Float): Box = Box(x + dx, y + dy, w, h)
    fun round(): RoundRectangle2D.Float = RoundRectangle2D.Float(x, y, w, h, 0f, 0f)
    fun contains(px: Double, py: Double): Boolean = px >= x && px < right && py >= y && py < bottom
}

object Draw {

    const val R_CARD = 14f
    const val R_CONTROL = 10f

    // ------------------------------------------------------------------ canvas

    fun background(g: Graphics2D, p: Palette, box: Box) {
        g.color = p.base
        g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())

        // One quiet radial light source, top-left, never a second one.
        val radius = max(box.w, box.h) * 0.85f
        val center = Point2D.Float(box.x + box.w * 0.12f, box.y - box.h * 0.10f)
        val tint = if (p.isDark) p.alpha(p.accent, 0.055) else p.alpha(Color.WHITE, 0.9)
        runCatching {
            g.paint = RadialGradientPaint(center, radius, floatArrayOf(0f, 0.55f, 1f), arrayOf(tint, tint, p.alpha(p.base, 0.0)))
            g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())
        }
        if (p.isDark) noise(g, box, 0.018f)
    }

    private var noiseTile: BufferedImage? = null

    private fun noise(g: Graphics2D, box: Box, opacity: Float) {
        val tile = noiseTile ?: run {
            val img = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
            val rnd = java.util.Random(7)
            for (y in 0 until 128) for (x in 0 until 128) {
                val v = rnd.nextInt(255)
                img.setRGB(x, y, (v shl 24) or (v shl 16) or (v shl 8) or v)
            }
            noiseTile = img
            img
        }
        val old = g.composite
        g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, opacity)
        val tx = java.awt.TexturePaint(tile, java.awt.Rectangle(0, 0, 128, 128))
        g.paint = tx
        g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())
        g.composite = old
    }

    // ------------------------------------------------------------------ glass

    /**
     * The glass recipe from pulse-09: tint, gradient, inner top highlight, border, shadow.
     * `strong` is hover/elevated, `accentHair` marks hero cards.
     */
    fun glass(g: Graphics2D, p: Palette, box: Box, radius: Float = R_CARD, strong: Boolean = false, accentHair: Color? = null, shadow: Boolean = true) {
        val shape = RoundRectangle2D.Float(box.x, box.y, box.w, box.h, radius * 2, radius * 2)
        if (shadow && p.isDark) {
            val old = g.color
            g.color = Color(0, 0, 0, 70)
            g.fill(RoundRectangle2D.Float(box.x, box.y + 6, box.w, box.h, radius * 2, radius * 2))
            g.color = old
        }
        g.color = if (strong) p.glassTintStrong else p.glassTint
        g.fill(shape)

        val oldPaint = g.paint
        g.paint = GradientPaint(
            box.x, box.y, if (p.isDark) Color(255, 255, 255, 12) else Color(255, 255, 255, 210),
            box.x, box.y + box.h * 0.62f, Color(255, 255, 255, 0)
        )
        g.fill(shape)
        g.paint = oldPaint

        g.color = if (p.isDark) p.glassBorder else p.alpha(p.textPrimary, 0.09)
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, radius * 2, radius * 2))

        // Inner top highlight: a 1 px arc, not a full outline.
        g.color = if (p.isDark) p.glassHighlight else Color(255, 255, 255, 240)
        g.stroke = BasicStroke(1f)
        g.drawArc((box.x + radius).toInt(), (box.y + 1).toInt(), (box.w - radius * 2).toInt().coerceAtLeast(2), (radius * 2).toInt(), 20, 140)
        g.drawLine((box.x + radius).toInt(), (box.y + 1).toInt(), (box.right - radius).toInt(), (box.y + 1).toInt())

        if (accentHair != null) {
            g.paint = GradientPaint(box.x, box.y, p.alpha(accentHair, 0.85), box.right, box.y, p.alpha(accentHair, 0.05))
            g.stroke = BasicStroke(1.4f)
            g.drawLine(box.x.toInt() + 14, box.y.toInt() + 1, (box.right - 14).toInt(), box.y.toInt() + 1)
            g.paint = oldPaint
        }
    }

    fun well(g: Graphics2D, p: Palette, box: Box, radius: Float = 8f) {
        g.color = if (p.isDark) p.sunken else p.sunken
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, radius * 2, radius * 2))
        g.color = p.alpha(p.glassBorder, 0.5)
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, radius * 2, radius * 2))
    }

    // ------------------------------------------------------------------ text

    fun text(g: Graphics2D, font: Font, color: Color, s: String, x: Float, y: Float) {
        g.font = font
        g.color = color
        g.drawString(s, x, y)
    }

    fun textRight(g: Graphics2D, font: Font, color: Color, s: String, right: Float, y: Float) {
        g.font = font
        text(g, font, color, s, right - g.fontMetrics.stringWidth(s), y)
    }

    fun textCenter(g: Graphics2D, font: Font, color: Color, s: String, cx: Float, y: Float) {
        g.font = font
        text(g, font, color, s, cx - g.fontMetrics.stringWidth(s) / 2f, y)
    }

    fun wrap(g: Graphics2D, font: Font, color: Color, s: String, box: Box, lineHeight: Float, maxLines: Int = 6): Float {
        g.font = font
        val words = s.split(' ')
        var line = StringBuilder()
        var y = box.y + g.fontMetrics.ascent
        var lines = 0
        fun flush(): Boolean {
            if (line.isEmpty()) return true
            g.color = color
            g.drawString(line.toString(), box.x, y)
            y += lineHeight
            lines++
            line = StringBuilder()
            return lines < maxLines
        }
        for (w in words) {
            val candidate = if (line.isEmpty()) w else "$line $w"
            if (g.fontMetrics.stringWidth(candidate) > box.w && line.isNotEmpty()) {
                if (!flush()) return y
            }
            if (line.isNotEmpty()) line.append(' ')
            line.append(w)
        }
        flush()
        return y
    }

    fun truncate(g: Graphics2D, font: Font, s: String, maxWidth: Float): String {
        g.font = font
        if (g.fontMetrics.stringWidth(s) <= maxWidth) return s
        var t = s
        while (t.length > 2 && g.fontMetrics.stringWidth("$t…") > maxWidth) t = t.dropLast(1)
        return "$t…"
    }

    /** Uppercase unit label: 11 px, tertiary, tracked. */
    fun unit(g: Graphics2D, p: Palette, scale: Float, s: String, x: Float, y: Float) {
        text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * scale), p.textTertiary, s.fr(), x, y)
    }

    private fun String.fr(): String = this

    fun label(g: Graphics2D, p: Palette, scale: Float, s: String, x: Float, y: Float, color: Color = p.textSecondary, size: Float = 13f) {
        text(g, Fonts.derive(Fonts.display, Font.PLAIN, size * scale), color, s, x, y)
    }

    fun heading(g: Graphics2D, p: Palette, scale: Float, s: String, x: Float, y: Float, size: Float = 22f) {
        text(g, Fonts.derive(Fonts.display, Font.BOLD, size * scale), p.textPrimary, s, x, y)
    }

    // ------------------------------------------------------------------ controls

    fun pill(g: Graphics2D, p: Palette, box: Box, text: String, fg: Color, bg: Color, scale: Float, border: Color? = null) {
        g.color = bg
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, box.h, box.h))
        if (border != null) {
            g.color = border
            g.stroke = BasicStroke(1f)
            g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, box.h, box.h))
        }
        textCenter(g, Fonts.derive(Fonts.display, Font.BOLD, 11f * scale), fg, text, box.cx, box.cy + 4f * scale)
    }

    fun chip(g: Graphics2D, p: Palette, box: Box, text: String, color: Color, scale: Float) {
        pill(g, p, box, text, color, p.alpha(color, if (p.isDark) 0.14 else 0.12), scale, p.alpha(color, 0.30))
    }

    fun keycap(g: Graphics2D, p: Palette, box: Box, text: String, scale: Float) {
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.06) else p.alpha(p.textPrimary, 0.05)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 6f, 6f))
        g.color = p.glassBorder
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, 6f, 6f))
        textCenter(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * scale), p.textSecondary, text, box.cx, box.cy + 3.5f * scale)
    }

    fun button(g: Graphics2D, p: Palette, box: Box, text: String, scale: Float, primary: Boolean = false, hover: Boolean = false, danger: Boolean = false) {
        val accent = when {
            danger -> p.danger
            primary -> p.accent
            else -> p.textSecondary
        }
        g.color = when {
            primary -> p.alpha(accent, if (hover) 0.22 else 0.16)
            danger -> p.alpha(accent, if (hover) 0.18 else 0.10)
            else -> if (hover) p.glassTintStrong else p.glassTint
        }
        val shape = RoundRectangle2D.Float(box.x, box.y, box.w, box.h, R_CONTROL * 2, R_CONTROL * 2)
        g.fill(shape)
        g.color = p.alpha(accent, if (primary || danger) 0.45 else 0.18)
        g.stroke = BasicStroke(1f)
        g.draw(shape)
        val font = Fonts.derive(Fonts.display, Font.BOLD, 12f * scale)
        textCenter(g, font, if (primary || danger) accent else p.textPrimary, text, box.cx, box.cy + 4f * scale)
    }

    fun toggle(g: Graphics2D, p: Palette, box: Box, on: Boolean) {
        val h = box.h
        g.color = if (on) p.alpha(p.accent, 0.75) else (if (p.isDark) p.alpha(Color.WHITE, 0.12) else p.alpha(p.textPrimary, 0.14))
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, h, h, h))
        g.color = if (p.isDark) Color(0xE8, 0xEC, 0xF4) else Color.WHITE
        val d = h - 6f
        val x = if (on) box.right - d - 3f else box.x + 3f
        g.fill(Ellipse2D.Float(x, box.y + 3f, d, d))
    }

    /** Three-line statistic column: label, value, optional sub-line. */
    fun statColumn(g: Graphics2D, p: Palette, box: Box, scale: Float, label: String, value: String, sub: String? = null, color: Color? = null) {
        text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * scale), p.textTertiary, label.uppercase(), box.x, box.y + 10f * scale)
        text(g, Fonts.derive(Fonts.mono, Font.BOLD, 15f * scale), color ?: p.textPrimary, value, box.x, box.y + 30f * scale)
        if (sub != null) text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * scale), p.textSecondary, sub, box.x, box.y + 45f * scale)
    }

    /** Vertical bar whose fill grows from the bottom; used for per-core frequency. */
    fun progressV(g: Graphics2D, p: Palette, box: Box, fraction: Double, color: Color) {
        g.color = p.alpha(if (p.isDark) Color.WHITE else p.textPrimary, 0.07)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 3f, 3f))
        val h = (box.h * fraction.coerceIn(0.0, 1.0)).toFloat()
        if (h > 0.5f) {
            g.color = p.alpha(color, 0.85)
            g.fill(RoundRectangle2D.Float(box.x, box.bottom - h, box.w, h, 3f, 3f))
        }
    }

    fun progress(g: Graphics2D, p: Palette, box: Box, fraction: Double, color: Color) {
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.08) else p.alpha(p.textPrimary, 0.09)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, box.h, box.h))
        val w = (box.w * fraction.coerceIn(0.0, 1.0)).toFloat()
        if (w > 0.5f) {
            g.color = color
            g.fill(RoundRectangle2D.Float(box.x, box.y, max(w, box.h), box.h, box.h, box.h))
        }
    }

    /** Circular gauge with a value arc. Used for temperature, power and battery. */
    fun gauge(g: Graphics2D, p: Palette, box: Box, fraction: Double, color: Color, value: String, caption: String, scale: Float) {
        val d = min(box.w, box.h)
        val arc = Box(box.cx - d / 2, box.cy - d / 2, d, d)
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.07) else p.alpha(p.textPrimary, 0.08)
        g.stroke = BasicStroke(7f * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawArc(arc.x.toInt(), arc.y.toInt(), arc.w.toInt(), arc.h.toInt(), 135, 270)
        g.color = color
        g.drawArc(arc.x.toInt(), arc.y.toInt(), arc.w.toInt(), arc.h.toInt(), 135, (270 * fraction.coerceIn(0.0, 1.0)).toInt())
        textCenter(g, Fonts.derive(Fonts.display, Font.BOLD, 20f * scale), p.textPrimary, value, box.cx, box.cy + 6f * scale)
        textCenter(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * scale), p.textTertiary, caption.uppercase(), box.cx, box.cy + 20f * scale)
    }

    fun donut(g: Graphics2D, p: Palette, box: Box, slices: List<Pair<Double, Color>>, centerTitle: String, centerSub: String, scale: Float) {
        val d = min(box.w, box.h)
        val x = box.cx - d / 2
        val y = box.cy - d / 2
        g.stroke = BasicStroke(14f * scale, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.06) else p.alpha(p.textPrimary, 0.07)
        g.draw(Ellipse2D.Float(x, y, d, d))
        var angle = -90.0
        for ((value, color) in slices) {
            val sweep = value.coerceIn(0.0, 1.0) * 360.0
            if (sweep <= 0.2) continue
            g.color = color
            g.drawArc(x.toInt(), y.toInt(), d.toInt(), d.toInt(), angle.roundToInt(), ceil(sweep).toInt())
            angle += sweep
        }
        if (centerTitle.isNotBlank()) {
            textCenter(g, Fonts.derive(Fonts.display, Font.BOLD, 20f * scale), p.textPrimary, centerTitle, box.cx, box.cy + 4f * scale)
            textCenter(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * scale), p.textTertiary, centerSub.uppercase(), box.cx, box.cy + 20f * scale)
        }
    }

    // ------------------------------------------------------------------ charts

    data class Series(val label: String, val color: Color, val values: FloatArray?)

    /**
     * Segmented line/area chart. Null values break the line instead of drawing through a gap:
     * an interpolated line would claim samples that do not exist.
     */
    fun chart(
        g: Graphics2D,
        p: Palette,
        box: Box,
        series: List<Series>,
        maxValue: Double,
        scale: Float,
        area: Boolean = true,
        grid: Boolean = true,
        labels: List<String> = emptyList(),
        unit: String = "",
        precision: Int = 0,
        zeroFloor: Boolean = true,
        strokeWidth: Float = 1.8f,
        yFormat: ((Double) -> String)? = null
    ) {
        if (box.w < 8 || box.h < 8) return
        // Reserve a measured gutter so long y-axis labels ("100 %", "1.2 Gbit/s") never spill past
        // the card edge and get clipped. Cap at 28% so a narrow phone chart still has a plot.
        val rows = 4
        val labelFont = Fonts.derive(Fonts.mono, Font.PLAIN, 9f * scale)
        var gutter = 0f
        val yLabels = ArrayList<String>(rows + 1)
        if (grid) {
            g.font = labelFont
            val fm = g.fontMetrics
            for (i in 0..rows) {
                val value = maxValue * (1.0 - i.toDouble() / rows)
                val txt = yFormat?.invoke(value) ?: compact(value, precision)
                yLabels += txt
                gutter = max(gutter, fm.stringWidth(txt).toFloat())
            }
            gutter = (gutter + 8f * scale).coerceIn(4f * scale, box.w * 0.28f)
        }
        val plot = box.inset(gutter, 6f * scale, 0f, 18f * scale)
        if (grid) {
            g.stroke = BasicStroke(1f)
            g.color = p.alpha(p.glassBorder, 0.55)
            for (i in 0..rows) {
                val y = plot.y + plot.h * i / rows
                g.drawLine(plot.x.toInt(), y.toInt(), plot.right.toInt(), y.toInt())
                textRight(g, labelFont, p.textTertiary, yLabels[i], plot.x - 6f * scale, y + 3f * scale)
            }
        }
        for ((index, s) in series.withIndex()) {
            val values = s.values ?: continue
            if (values.size < 1) continue
            val step = if (values.size == 1) 0f else plot.w / (values.size - 1)
            val path = Path2D.Float()
            val fill = Path2D.Float()
            var open = false
            var lastX = 0f
            var firstX = 0f
            val baseline = plot.bottom
            for (i in values.indices) {
                val v = values[i]
                if (!v.isFinite()) {
                    open = false
                    continue
                }
                val x = plot.x + step * i
                val y = plot.bottom - (min(v.toDouble(), maxValue) / maxValue * plot.h).toFloat()
                if (!open) {
                    path.moveTo(x, y)
                    if (area) {
                        fill.moveTo(x, baseline)
                        fill.lineTo(x, y)
                        firstX = x
                    }
                    open = true
                } else {
                    path.lineTo(x, y)
                    if (area) fill.lineTo(x, y)
                }
                lastX = x
            }
            if (area) {
                // Close each contiguous run at the baseline by tracing the path bounds is not
                // possible; instead fill the path with a translucent gradient clipped to it.
                g.paint = GradientPaint(0f, plot.y, p.alpha(s.color, 0.26), 0f, plot.bottom, p.alpha(s.color, 0.0))
                g.stroke = BasicStroke(strokeWidth + 3f)
                g.draw(path)
                g.paint = null
            }
            g.color = s.color
            g.stroke = BasicStroke(strokeWidth * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(path)
            if (index == 0 && values.isNotEmpty() && labels.isNotEmpty()) {
                @Suppress("UNUSED_VARIABLE") val ignored = lastX
            }
        }
        if (labels.isNotEmpty()) {
            g.font = Fonts.derive(Fonts.mono, Font.PLAIN, 9f * scale)
            g.color = p.textTertiary
            val n = labels.size
            for ((i, label) in labels.withIndex()) {
                val x = plot.x + plot.w * i / (n - 1).coerceAtLeast(1)
                val w = g.fontMetrics.stringWidth(label)
                val clamped = x.coerceIn(plot.x + w / 2f, plot.right - w / 2f)
                g.drawString(label, clamped - w / 2f, box.bottom - 2f * scale)
            }
        }
        if (unit.isNotBlank()) {
            unit(g, p, scale, unit, box.x, box.y + 10f * scale)
        }
    }

    fun sparkline(g: Graphics2D, p: Palette, box: Box, values: FloatArray, color: Color, scale: Float, maxOverride: Double? = null, fill: Boolean = true) {
        val finite = values.filter { it.isFinite() }
        if (finite.size < 2) {
            g.color = p.alpha(p.textTertiary, 0.35)
            g.stroke = BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(3f, 4f), 0f)
            g.drawLine(box.x.toInt(), box.cy.toInt(), box.right.toInt(), box.cy.toInt())
            unit(g, p, scale, "collecting", box.x, box.cy - 6f * scale)
            return
        }
        val maxV = maxOverride ?: finite.max().toDouble().coerceAtLeast(1.0)
        val minV = min(0.0, finite.min().toDouble())
        val range = (maxV - minV).coerceAtLeast(1e-6)
        val step = box.w / (values.size - 1).coerceAtLeast(1)
        val path = Path2D.Float()
        var open = false
        var first = 0f
        var last = 0f
        for (i in values.indices) {
            val v = values[i]
            if (!v.isFinite()) { open = false; continue }
            val x = box.x + step * i
            val y = box.bottom - ((v - minV) / range * box.h).toFloat()
            if (!open) { path.moveTo(x, y); if (i == 0) first = x; open = true } else path.lineTo(x, y)
            last = x
        }
        if (fill) {
            g.paint = GradientPaint(0f, box.y, p.alpha(color, 0.22), 0f, box.bottom, p.alpha(color, 0.0))
            g.stroke = BasicStroke(4f)
            g.draw(path)
            g.paint = null
        }
        g.color = color
        g.stroke = BasicStroke(1.6f * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(path)
        if (last > 0) {
            g.color = color
            g.fill(Ellipse2D.Float(last - 2f, box.y + box.h * 0.5f - 2f, 4f, 4f))
        }
        @Suppress("UNUSED_VARIABLE") val unused = first
    }

    fun hbar(g: Graphics2D, p: Palette, box: Box, fraction: Double, color: Color) {
        progress(g, p, box, fraction, color)
    }

    fun heatCell(g: Graphics2D, p: Palette, box: Box, value: Double, color: Color, label: String?, scale: Float) {
        val f = (value / 100.0).coerceIn(0.0, 1.0)
        g.color = p.mix(if (p.isDark) Color(255, 255, 255, 10) else Color(0, 0, 0, 10), color, f)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 4f, 4f))
        g.color = p.alpha(color, 0.18 + 0.5 * f)
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, 4f, 4f))
        if (label != null && box.h > 22f) {
            textCenter(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * scale), p.textSecondary, label, box.cx, box.bottom - 4f * scale)
        }
    }

    fun crosshair(g: Graphics2D, p: Palette, box: Box, x: Float) {
        g.color = p.alpha(p.textPrimary, 0.25)
        g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 1f, floatArrayOf(3f, 3f), 0f)
        g.drawLine(x.toInt(), box.y.toInt(), x.toInt(), box.bottom.toInt())
    }

    fun tooltip(g: Graphics2D, p: Palette, box: Box, title: String, lines: List<String>, scale: Float) {
        glass(g, p, box, 10f, strong = true)
        text(g, Fonts.derive(Fonts.display, Font.BOLD, 12f * scale), p.textPrimary, title, box.x + 10f * scale, box.y + 18f * scale)
        for ((i, line) in lines.withIndex()) {
            text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * scale), p.textSecondary, line, box.x + 10f * scale, box.y + (34 + i * 14) * scale)
        }
    }

    fun compact(value: Double, precision: Int = 0): String = dev.pulse.core.model.Format.compact(value)

    fun shadowOnly(g: Graphics2D, box: Box) {
        g.color = Color(0, 0, 0, 80)
        g.fill(RoundRectangle2D.Float(box.x, box.y + 4, box.w, box.h, 20f, 20f))
    }

    fun clip(g: Graphics2D, box: Box, body: () -> Unit) {
        val old = g.clip
        g.clip = RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 12f, 12f)
        body()
        g.clip = old
    }

    fun line(g: Graphics2D, color: Color, x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 1f) {
        g.color = color
        g.stroke = BasicStroke(width)
        g.drawLine(x1.toInt(), y1.toInt(), x2.toInt(), y2.toInt())
    }

    fun shape(g: Graphics2D, color: Color, s: Shape) {
        g.color = color
        g.fill(s)
    }

    fun dot(g: Graphics2D, color: Color, x: Float, y: Float, r: Float = 3f) {
        g.color = color
        g.fill(Ellipse2D.Float(x - r, y - r, r * 2, r * 2))
    }

    fun abs(v: Float): Float = kotlin.math.abs(v)
}
