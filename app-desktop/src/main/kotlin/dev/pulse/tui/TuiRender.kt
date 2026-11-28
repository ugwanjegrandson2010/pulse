package dev.pulse.tui

import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Snapshot
import dev.pulse.core.alerts.Severity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Foreground roles. Kept semantic (not raw RGB) so depth and theme are palette decisions. */
enum class Fg { ACCENT, ACCENT2, TEXT, DIM, FAINT, OK, WARN, BAD }

/** Background roles used for the "glass" bands: header, soft rows, selection. */
enum class Bg { HDR, SOFT, SEL }

data class Style(
    val fg: Fg? = null,
    val bg: Bg? = null,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val rev: Boolean = false
)

/** Maps semantic roles to SGR sequences for one color depth and theme. */
class Palette(val depth: ColorDepth, val dark: Boolean) {

    private val cache = HashMap<Style, String>()

    private fun fgRgb(role: Fg): IntArray = if (dark) when (role) {
        Fg.ACCENT -> intArrayOf(86, 200, 252)
        Fg.ACCENT2 -> intArrayOf(168, 140, 250)
        Fg.TEXT -> intArrayOf(230, 234, 240)
        Fg.DIM -> intArrayOf(138, 150, 166)
        Fg.FAINT -> intArrayOf(92, 102, 118)
        Fg.OK -> intArrayOf(64, 200, 150)
        Fg.WARN -> intArrayOf(244, 190, 70)
        Fg.BAD -> intArrayOf(248, 116, 116)
    } else when (role) {
        Fg.ACCENT -> intArrayOf(8, 116, 168)
        Fg.ACCENT2 -> intArrayOf(104, 60, 196)
        Fg.TEXT -> intArrayOf(34, 40, 50)
        Fg.DIM -> intArrayOf(98, 110, 126)
        Fg.FAINT -> intArrayOf(150, 160, 176)
        Fg.OK -> intArrayOf(10, 148, 104)
        Fg.WARN -> intArrayOf(174, 116, 8)
        Fg.BAD -> intArrayOf(194, 44, 44)
    }

    private fun bgRgb(role: Bg): IntArray = if (dark) when (role) {
        Bg.HDR -> intArrayOf(22, 26, 36)
        Bg.SOFT -> intArrayOf(31, 35, 47)
        Bg.SEL -> intArrayOf(44, 62, 82)
    } else when (role) {
        Bg.HDR -> intArrayOf(234, 238, 245)
        Bg.SOFT -> intArrayOf(245, 247, 251)
        Bg.SEL -> intArrayOf(212, 226, 242)
    }

    fun sgr(style: Style): String = cache.getOrPut(style) { buildSgr(style) }

    private fun buildSgr(style: Style): String {
        val codes = ArrayList<String>()
        style.fg?.let { codes += fgCode(it) }
        style.bg?.let { codes += bgCode(it) }
        if (style.bold) codes += "1"
        if (style.dim) codes += "2"
        if (style.rev) codes += "7"
        return if (codes.isEmpty()) "\u001b[0m" else "\u001b[0m\u001b[" + codes.joinToString(";") + "m"
    }

    private fun fgCode(role: Fg): String = when (depth) {
        ColorDepth.MONO -> when (role) {
            Fg.TEXT -> ""
            Fg.DIM, Fg.FAINT -> "2"
            else -> "1"
        }
        ColorDepth.C16 -> when (role) {
            Fg.ACCENT -> "96"; Fg.ACCENT2 -> "95"; Fg.TEXT -> "37"; Fg.DIM, Fg.FAINT -> "90"
            Fg.OK -> "92"; Fg.WARN -> "93"; Fg.BAD -> "91"
        }
        ColorDepth.C256 -> "38;5;" + cube(fgRgb(role))
        ColorDepth.TRUE -> "38;2;" + fgRgb(role).joinToString(";")
    }

    private fun bgCode(role: Bg): String = when (depth) {
        ColorDepth.MONO -> when (role) { Bg.SEL -> "7"; else -> "" }
        ColorDepth.C16 -> when (role) { Bg.SEL -> "7"; Bg.SOFT -> "100"; Bg.HDR -> "40" }
        ColorDepth.C256 -> "48;5;" + cube(bgRgb(role))
        ColorDepth.TRUE -> "48;2;" + bgRgb(role).joinToString(";")
    }

    companion object {
        /** Nearest xterm-256 cube index for an RGB triple. */
        fun cube(rgb: IntArray): Int {
            val (r, g, b) = rgb
            fun q(v: Int) = if (v < 48) 0 else if (v < 115) 1 else ((v - 35) / 40).coerceIn(0, 5)
            val i = 16 + 36 * q(r) + 6 * q(g) + q(b)
            // Near-grays read better on the xterm gray ramp than on the color cube.
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            return if (mx - mn < 10 && mx > 0) 232 + ((mx * 24) / 255).coerceIn(0, 23) else i
        }

        fun detect(term: String?, colorterm: String?, extra256: Boolean, noColor: Boolean, overrideName: String?): ColorDepth {
            overrideName?.lowercase()?.let { name ->
                when (name) {
                    "mono", "none", "off" -> return ColorDepth.MONO
                    "16", "basic", "ansi" -> return ColorDepth.C16
                    "256", "256color" -> return ColorDepth.C256
                    "true", "truecolor", "24" -> return ColorDepth.TRUE
                }
            }
            if (noColor) return ColorDepth.MONO
            val t = term.orEmpty().lowercase()
            if (t.isEmpty() || t == "dumb") return ColorDepth.MONO
            val tc = colorterm.orEmpty().lowercase()
            if (tc.contains("truecolor") || tc.contains("24bit") || t.contains("direct")) return ColorDepth.TRUE
            if (t.contains("256color") || extra256) return ColorDepth.C256
            return ColorDepth.C16
        }
    }
}

/**
 * A cell grid: every frame is drawn into cells (char + semantic style) and flushed as one
 * ANSI write. Grids are full-width, full-height, so a frame completely overwrites the last
 * one regardless of terminal size changes; wide (CJK/emoji) characters occupy two cells.
 */
class FrameBuf(val cols: Int, val rows: Int) {

    private val chars = CharArray(cols * rows) { ' ' }
    private val styles = Array(cols * rows) { Style() }

    private fun idx(x: Int, y: Int) = y * cols + x

    fun put(x0: Int, y: Int, text: String, style: Style) {
        var x = x0
        if (y < 0 || y >= rows) return
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            val w = charWidth(cp)
            if (x >= cols) break
            if (x >= 0) {
                chars[idx(x, y)] = cp.toChar()
                styles[idx(x, y)] = style
                if (w == 2 && x + 1 < cols) {
                    chars[idx(x + 1, y)] = CONT
                    styles[idx(x + 1, y)] = style
                }
            }
            x += w
            i += n
        }
    }

    fun fill(x: Int, y: Int, w: Int, h: Int, ch: Char, style: Style) {
        for (dy in 0 until h) {
            val yy = y + dy
            if (yy < 0 || yy >= rows) continue
            for (dx in 0 until w) {
                val xx = x + dx
                if (xx < 0 || xx >= cols) continue
                chars[idx(xx, yy)] = ch
                styles[idx(xx, yy)] = style
            }
        }
    }

    /** Box with optional embedded title: `╭ Title ────────╮`. */
    fun box(x: Int, y: Int, w: Int, h: Int, style: Style, title: String? = null, titleStyle: Style? = null) {
        if (w < 2 || h < 2) return
        val top = Style(style.fg, style.bg)
        val tl = "╭"; val tr = "╮"; val bl = "╰"; val br = "╯"
        put(x, y, tl, top)
        put(x + w - 1, y, tr, top)
        put(x, y + h - 1, bl, top)
        put(x + w - 1, y + h - 1, br, top)
        for (i in 1 until w - 1) {
            put(x + i, y, "─", top)
            put(x + i, y + h - 1, "─", top)
        }
        for (i in 1 until h - 1) {
            put(x, y + i, "│", top)
            put(x + w - 1, y + i, "│", top)
        }
        if (title != null && w > 6) {
            val label = " $title "
            val clipped = label.take((w - 4).coerceAtLeast(1))
            put(x + 1, y, clipped, titleStyle ?: Style(Fg.ACCENT, bold = true))
        }
    }

    fun toFrame(palette: Palette): String {
        val sb = StringBuilder(cols * rows * 2)
        sb.append("\u001b[0m")
        var last = "\u001b[0m"
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                val i = idx(x, y)
                if (chars[i] == CONT) continue
                val s = palette.sgr(styles[i])
                if (s != last) { sb.append(s); last = s }
                sb.append(chars[i])
            }
            if (y != rows - 1) { sb.append("\r\n"); last = "\u001b[0m" }
        }
        return sb.toString()
    }

    companion object {
        private const val CONT = '\u0000'

        fun charWidth(cp: Int): Int = when (cp) {
            in 0x1100..0x115F, in 0x2E80..0x303E, in 0x3041..0x33FF, in 0x3400..0x4DBF,
            in 0x4E00..0x9FFF, in 0xA000..0xA4CF, in 0xAC00..0xD7A3, in 0xF900..0xFAFF,
            in 0xFE30..0xFE6F, in 0xFF00..0xFF60, in 0xFFE0..0xFFE6,
            in 0x1F300..0x1F64F, in 0x1F900..0x1F9FF, in 0x20000..0x3FFFD -> 2
            else -> 1
        }

        fun width(text: String): Int {
            var w = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                w += charWidth(cp)
                i += Character.charCount(cp)
            }
            return w
        }

        /** Cuts [text] so it displays at most [maxW] columns. */
        fun clip(text: String, maxW: Int): String {
            if (maxW <= 0) return ""
            if (width(text) <= maxW) return text
            val sb = StringBuilder()
            var w = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val cw = charWidth(cp)
                if (w + cw > maxW) break
                sb.appendCodePoint(cp)
                w += cw
                i += Character.charCount(cp)
            }
            return sb.toString()
        }
    }
}

private const val BLOCK_TOP = "▁▂▃▄▅▆▇"
private const val BLOCK_FULL = "█"
private const val BLOCK_SPARK = " ▁▂▃▄▅▆▇█"

// ---------------------------------------------------------------------- charts

/** Single-row sparkline, newest at the right. Nulls render as gaps ('·'), never as zero. */
fun sparkLine(buf: FrameBuf, x: Int, y: Int, w: Int, values: List<Double?>, min: Double, max: Double, role: Fg, markLast: Boolean = true) {
    if (w <= 0) return
    val n = values.size
    val start = n - w
    var lastNonNull = -1
    for (i in 0 until n) if (values[i] != null) lastNonNull = i
    for (col in 0 until w) {
        val i = start + col
        val v = if (i < 0) null else values[i]
        if (v == null) {
            buf.put(x + col, y, "·", Style(Fg.FAINT))
            continue
        }
        val norm = ((v - min) / (max - min).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        val lvl = (norm * 8).roundToInt().coerceIn(0, 8)
        val ch = BLOCK_SPARK[lvl]
        val fg = if (max <= 100.0001 && min >= -0.0001) VFormat.pctRole(v) else role
        val isLast = markLast && i == lastNonNull
        val style = Style(fg, bold = isLast, rev = isLast && ch == ' ')
        buf.put(x + col, y, ch.toString(), style)
    }
}

/** Multi-row area chart. Colour follows the value for percentages, the role otherwise. */
fun areaChart(
    buf: FrameBuf, x: Int, y: Int, w: Int, h: Int,
    values: List<Double?>, kind: VKind, role: Fg,
    fixedMax: Double? = null, fixedMin: Double? = null
) {
    if (w <= 0 || h <= 0) return
    val nonNull = values.filterNotNull()
    if (nonNull.isEmpty()) return
    val autoMax = nonNull.max() * 1.05 + 1e-9
    val autoMin = if (kind == VKind.CELSIUS) nonNull.min() - 1.0 else 0.0
    val vmax = fixedMax ?: autoMax
    val vmin = fixedMin ?: autoMin
    val span = (vmax - vmin).coerceAtLeast(1e-9)
    val n = values.size
    for (col in 0 until w) {
        val i = if (n <= w) col - (w - n) else n - w + col
        val v = if (i in 0 until n) values[i] else null
        if (v == null) {
            if (i >= 0) buf.put(x + col, y + h - 1, "·", Style(Fg.FAINT))
            continue
        }
        val norm = ((v - vmin) / span).coerceIn(0.0, 1.0)
        val level = (norm * h * 8).roundToInt().coerceIn(0, h * 8)
        val fg = when {
            kind == VKind.PCT -> VFormat.pctRole(v)
            else -> role
        }
        for (row in 0 until h) {
            val idx = level - row * 8
            if (idx <= 0) continue
            val ch = if (idx >= 8) BLOCK_FULL else BLOCK_TOP[idx - 1].toString()
            buf.put(x + col, y + h - 1 - row, ch, Style(fg, bold = idx >= 8 && row == (level / 8) - 1))
        }
    }
}

// ---------------------------------------------------------------------- screens

object TuiRender {

    private const val HEADER = 3
    private const val FOOTER = 2

    fun render(v: TuiView): FrameBuf {
        val buf = FrameBuf(v.cols, v.rows)
        header(buf, v)
        footer(buf, v)
        val bodyY = HEADER
        val bodyH = (v.rows - HEADER - FOOTER).coerceAtLeast(1)
        if (v.terminalTooSmall) tooSmall(buf, v, bodyY, bodyH) else when (v.screen) {
            TuiScreen.OVERVIEW -> overview(buf, v, bodyY, bodyH)
            TuiScreen.METRICS -> metrics(buf, v, bodyY, bodyH)
            TuiScreen.PROCESSES -> processes(buf, v, bodyY, bodyH)
            TuiScreen.HARDWARE -> hardware(buf, v, bodyY, bodyH)
            TuiScreen.HISTORY -> history(buf, v, bodyY, bodyH)
            TuiScreen.HELP -> help(buf, v, bodyY, bodyH)
        }
        return buf
    }

    private fun tooSmall(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        val msg = "Terminal too small — Pulse needs 60×18 (this is ${v.cols}×${v.rows})"
        buf.put(max(0, (v.cols - FrameBuf.width(msg)) / 2), y + h / 2, msg, Style(Fg.WARN, bold = true))
    }

    // ---------------------------------------------------------------- header

    private fun header(buf: FrameBuf, v: TuiView) {
        val hdr = Style(bg = Bg.HDR)
        buf.fill(0, 0, v.cols, 2, ' ', hdr)
        // Row 0: identity left, live status right.
        var x = 1
        fun seg(text: String, style: Style) { buf.put(x, 0, text, style); x += FrameBuf.width(text) }
        seg("▌PULSE▐", Style(Fg.ACCENT, Bg.HDR, bold = true))
        seg(" ${v.version}", Style(Fg.DIM, Bg.HDR))
        seg("  │  ", Style(Fg.FAINT, Bg.HDR))
        seg(v.hostname, Style(Fg.TEXT, Bg.HDR, bold = true))
        seg("  │  up ", Style(Fg.DIM, Bg.HDR))
        seg(v.uptimeLabel, Style(Fg.TEXT, Bg.HDR))
        if (v.demo) seg("  │  DEMO", Style(Fg.ACCENT2, Bg.HDR, bold = true))
        val right = ArrayList<Pair<String, Style>>()
        if (v.alerts.isNotEmpty()) {
            val worst = if (v.alerts.any { it.severity == Severity.CRITICAL }) Fg.BAD else Fg.WARN
            right += "▲ ${v.alerts.size} alert${if (v.alerts.size == 1) "" else "s"}" to Style(worst, Bg.HDR, bold = true)
            right += "  │  " to Style(Fg.FAINT, Bg.HDR)
        }
        if (v.paused) right += "‖ PAUSED" to Style(Fg.WARN, Bg.HDR, bold = true)
        else right += "● LIVE" to Style(Fg.OK, Bg.HDR)
        right += "  │  " to Style(Fg.FAINT, Bg.HDR)
        right += v.clock to Style(Fg.TEXT, Bg.HDR)
        placeRight(buf, 0, v.cols, right)

        // Row 1: screen tabs. The right-hand status is only drawn when it cannot collide with
        // them — on a narrow terminal the tab bar wins, because it is the primary navigation.
        var tx = 1
        for (screen in TuiScreen.entries) {
            val active = screen == v.screen
            val label = " ${screen.digit} ${screen.title} "
            val style = if (active) Style(Fg.TEXT, Bg.SEL, bold = true) else Style(Fg.DIM, Bg.HDR)
            buf.put(tx, 1, label, style)
            tx += FrameBuf.width(label) + 1
        }
        val tabRight = listOf(
            "${v.intervalMs / 1000.0} s" to Style(Fg.DIM, Bg.HDR),
            "  │  " to Style(Fg.FAINT, Bg.HDR),
            v.probeNote to Style(Fg.FAINT, Bg.HDR)
        )
        val tabRightW = tabRight.sumOf { FrameBuf.width(it.first) }
        if (tx < v.cols - tabRightW - 2) placeRight(buf, 1, v.cols, tabRight)

        // Row 2: hairline.
        buf.fill(0, 2, v.cols, 1, '─', Style(Fg.FAINT))
    }

    private fun placeRight(buf: FrameBuf, y: Int, cols: Int, segs: List<Pair<String, Style>>) {
        val total = segs.sumOf { FrameBuf.width(it.first) }
        var x = cols - total - 1
        if (x < 0) x = 0
        for ((text, style) in segs) {
            buf.put(x, y, text, style)
            x += FrameBuf.width(text)
        }
    }

    // ---------------------------------------------------------------- footer

    private fun footer(buf: FrameBuf, v: TuiView) {
        val statusY = v.rows - 2
        val hintY = v.rows - 1
        val hdr = Style(bg = Bg.HDR)
        buf.fill(0, statusY, v.cols, 1, ' ', hdr)

        var x = 1
        fun seg(text: String, style: Style) { buf.put(x, statusY, text, style); x += FrameBuf.width(text) }
        if (v.paused) seg("‖ paused ", Style(Fg.WARN, Bg.HDR, bold = true))
        seg(v.probeNote, Style(Fg.DIM, Bg.HDR))
        seg("  ·  data ${v.dataDir}", Style(Fg.FAINT, Bg.HDR))

        when (v.prompt) {
            Prompt.FILTER -> placeRight(buf, statusY, v.cols, listOf(
                "filter: ${v.promptText}▌" to Style(Fg.ACCENT, Bg.HDR, bold = true),
                "  enter apply · esc cancel" to Style(Fg.FAINT, Bg.HDR)
            ))
            Prompt.CONFIRM_KILL -> {
                val t = v.confirmTarget
                placeRight(buf, statusY, v.cols, listOf(
                    "end ${t?.displayName ?: "?"} (pid ${t?.pid ?: "?"})? [y/N]▌" to Style(Fg.WARN, Bg.HDR, bold = true),
                    "  " to Style(Fg.FAINT, Bg.HDR)
                ))
            }
            Prompt.NONE -> v.message?.let {
                placeRight(buf, statusY, v.cols, listOf(it to Style(v.messageFg, Bg.HDR, bold = true)))
            }
        }

        val hints = when (v.screen) {
            TuiScreen.PROCESSES -> "↑↓ select · / filter · k end · c/m/i/n sort · Tab screens"
            TuiScreen.HISTORY -> "←→ series · PgUp/PgDn range · Tab screens"
            TuiScreen.HARDWARE -> "↑↓ PgUp/PgDn scroll · Tab screens"
            else -> "1-6 screens · Tab next · ←→ screen · p pause · r rate · t theme · ? help · q quit"
        }
        buf.put(1, hintY, FrameBuf.clip(hints, v.cols - 2), Style(Fg.FAINT))
    }

    // ---------------------------------------------------------------- overview

    private fun overview(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        val twoCol = v.cols >= 96 && h >= 20
        if (!twoCol) {
            val cardH = 5
            val shown = (h / cardH).coerceIn(1, 4)
            for (i in 0 until shown) {
                val (triple, role) = TuiState.CARDS[i]
                val (key, title, scaleMax) = triple
                metricCard(buf, 1, y + i * cardH, v.cols - 2, cardH, title, v.rings[key] ?: emptyList(), scaleMax, role, cardReason(v, key))
            }
            infoStrip(buf, v, 1, y + shown * cardH, v.cols - 2, h - shown * cardH)
            return
        }
        // Wide terminals: a 2x2 grid of cards with a status strip across the bottom.
        val cardW = (v.cols - 3) / 2
        val stripH = (h / 5).coerceIn(2, 8)
        val cardArea = h - stripH - 1
        val cardH = (cardArea / 2).coerceAtLeast(5)
        val cardH2 = (cardArea - cardH - 1).coerceAtLeast(5)
        for (i in 0 until 4) {
            val (triple, role) = TuiState.CARDS[i]
            val (key, title, scaleMax) = triple
            val cx = 1 + (i % 2) * (cardW + 1)
            val top = i < 2
            val cy = if (top) y else y + cardH + 1
            val ch = if (top) cardH else cardH2
            metricCard(buf, cx, cy, cardW, ch, title, v.rings[key] ?: emptyList(), scaleMax, role, cardReason(v, key))
        }
        infoStrip(buf, v, 1, y + cardArea + 1, v.cols - 2, stripH)
    }

    private fun cardReason(v: TuiView, key: String): String? {
        val series = when (key) {
            "card.mem" -> "mem.used.bytes"
            "card.net" -> "net.total.rx.rate"
            "card.cpu" -> "cpu.total.pct"
            "card.disk" -> "vol.root.used.pct"
            else -> key
        }
        val ring = v.rings[key]
        if (ring != null && ring.any { it != null }) return null
        val state = v.snapshot.reading(series).state
        return when (state) {
            is MetricState.Unavailable -> state.reason
            is MetricState.Error -> state.message
            else -> "no samples yet"
        }
    }

    private fun metricCard(
        buf: FrameBuf, x: Int, y: Int, w: Int, h: Int,
        title: String, ring: List<Double?>, scaleMax: Double,
        role: Fg, reason: String?
    ) {
        val label = if (h >= 4) title else null
        buf.box(x, y, w, h, Style(Fg.FAINT), label, Style(role, bold = true))
        if (h < 3) return
        val current = ring.lastOrNull { it != null }
        if (current == null) {
            buf.put(x + 2, y + 1, "n/a", Style(Fg.FAINT, bold = true))
            val why = reason ?: "not reported"
            buf.put(x + 7, y + 1, FrameBuf.clip("— $why", w - 9), Style(Fg.FAINT))
            buf.put(x + 2, y + 2, FrameBuf.clip("gaps are shown, never zero", w - 4), Style(Fg.FAINT, dim = true))
            return
        }
        val valueText = if (scaleMax in 1.0..100.0) Format.percent(current, 1) else Format.bytesPerSecond(current)
        buf.put(x + 2, y + 1, valueText, Style(role, bold = true))
        val right = sparkStats(ring)
        if (w - FrameBuf.width(valueText) - 4 > FrameBuf.width(right)) {
            val rx = x + w - 1 - FrameBuf.width(right) - 1
            buf.put(rx, y + 1, right, Style(Fg.DIM))
        }
        if (h >= 4) {
            val min = if (scaleMax > 0) 0.0 else (ring.filterNotNull().minOrNull() ?: 0.0)
            val max = if (scaleMax > 0) scaleMax else (ring.filterNotNull().maxOrNull() ?: 1.0)
            sparkLine(buf, x + 2, y + 2, w - 4, ring, min, max, role)
        }
        if (h >= 5) {
            val nonNull = ring.filterNotNull()
            val stats = if (nonNull.isEmpty()) "" else
                "avg ${fmtShort(nonNull.average(), scaleMax)} · max ${fmtShort(nonNull.max(), scaleMax)} · last ${nonNull.size} s"
            buf.put(x + 2, y + 3, FrameBuf.clip(stats, w - 4), Style(Fg.DIM, dim = true))
        }
    }

    private fun sparkStats(ring: List<Double?>): String {
        val n = ring.size
        return if (n == 0) "" else "${n}s"
    }

    private fun fmtShort(v: Double, scaleMax: Double): String =
        if (scaleMax in 1.0..100.0) Format.percent(v, 0) else Format.bytesPerSecond(v)

    private fun infoStrip(buf: FrameBuf, v: TuiView, x: Int, y: Int, w: Int, h: Int) {
        if (h <= 0 || y < 0) return
        val cov = v.snapshot.coverage
        var row = y
        if (row - y < h) {
            val pct = cov.availablePct
            val covStyle = when {
                cov.total == 0 -> Style(Fg.FAINT)
                pct >= 95.0 -> Style(Fg.OK)
                pct >= 80.0 -> Style(Fg.WARN)
                else -> Style(Fg.BAD)
            }
            var line = "Coverage "
            line += if (cov.total == 0) "unknown" else "${Format.percent(pct, 0)}"
            line += " · ${cov.total} series · ${cov.unavailable} unavailable · ${cov.errored} errored"
            if (v.demo) line += " · demo machine"
            buf.put(x, row++, FrameBuf.clip(line, w), covStyle)
        }
        for (alert in v.alerts) {
            if (row - y >= h) break
            val sev = if (alert.severity == Severity.CRITICAL) Fg.BAD else Fg.WARN
            val text = "▲ ${alert.label} — ${Format.percent(alert.current, 0)}"
            buf.put(x, row++, FrameBuf.clip(text, w), Style(sev, bold = true))
        }
        if (row - y < h) {
            buf.put(x, row, FrameBuf.clip("${v.snapshot.hostname} · ${v.platform}", w), Style(Fg.FAINT))
        }
    }

    // ---------------------------------------------------------------- metrics

    private fun metrics(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        val minPanel = 5
        val slots = (h / minPanel).coerceIn(1, TuiState.METRIC_KEYS.size)
        val panelH = h / slots
        var shown = 0
        for (meta in TuiState.METRIC_KEYS) {
            if (shown >= slots) break
            val ring = v.rings[meta.key] ?: emptyList()
            val py = y + shown * panelH
            val ph = if (shown == slots - 1) y + h - py else panelH
            metricPanel(buf, v, meta, ring, 1, py, v.cols - 2, ph)
            shown++
        }
    }

    private fun metricPanel(buf: FrameBuf, v: TuiView, meta: MetricMeta, ring: List<Double?>, x: Int, y: Int, w: Int, h: Int) {
        if (h < 3) return
        val current = ring.lastOrNull { it != null }
        val title = meta.label
        val now = current?.let { "  ${VFormat.of(meta, it)}" } ?: "  n/a"
        buf.box(x, y, w, h, Style(Fg.FAINT), title, Style(meta.role, bold = true))
        if (h >= 4 && FrameBuf.width(title + now) + 6 < w) {
            val rx = x + w - 1 - FrameBuf.width(now) - 1
            buf.put(rx, y, now, Style(if (current == null) Fg.FAINT else meta.role, bold = true))
        }
        if (current == null) {
            val reason = v.snapshot.reading(meta.key).state.let {
                when (it) {
                    is MetricState.Unavailable -> it.reason
                    is MetricState.Error -> it.message
                    else -> "waiting for the first sample"
                }
            }
            buf.put(x + 2, y + 1, FrameBuf.clip("n/a — $reason", w - 4), Style(Fg.FAINT))
            buf.put(x + 2, y + 2, FrameBuf.clip("an unavailable series is never plotted as zero", w - 4), Style(Fg.FAINT, dim = true))
            return
        }
        val graphH = h - 3
        val nonNull = ring.filterNotNull()
        val fixedMax = if (meta.kind == VKind.PCT) 100.0 else null
        areaChart(buf, x + 1, y + 1, w - 2, graphH, ring, meta.kind, meta.role, fixedMax)
        val stats = "now ${VFormat.of(meta, current)} · avg ${VFormat.ofKind(meta.kind, nonNull.average())}" +
            " · max ${VFormat.ofKind(meta.kind, nonNull.max())} · ${nonNull.size} pts"
        buf.put(x + 2, y + h - 2, FrameBuf.clip(stats, w - 4), Style(Fg.DIM, dim = true))
    }

    // ---------------------------------------------------------------- processes

    private fun processes(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        if (h < 3) return
        val tableH = h - 1
        // Column layout, right to left; narrow terminals drop columns from the left.
        val showUser = v.cols >= 92
        val showState = v.cols >= 78
        val xMem = v.cols - 11
        val xCpu = xMem - 9
        val xState = xCpu - 9
        val xUser = xState - 9
        val xPid = xUser - 9
        val nameW = (xPid - 3).coerceAtLeast(6)

        val hdr = Style(bg = Bg.HDR)
        buf.fill(0, y, v.cols, 1, ' ', hdr)
        buf.put(1, y, "NAME", Style(Fg.DIM, Bg.HDR, bold = true))
        buf.put(xPid, y, "PID", Style(Fg.DIM, Bg.HDR, bold = true))
        if (showUser) buf.put(xUser, y, "USER", Style(Fg.DIM, Bg.HDR, bold = true))
        if (showState) buf.put(xState, y, "STATE", Style(Fg.DIM, Bg.HDR, bold = true))
        buf.put(xCpu, y, "CPU%", Style(Fg.DIM, Bg.HDR, bold = true))
        buf.put(xMem, y, "MEM", Style(Fg.DIM, Bg.HDR, bold = true))

        val rowsAvail = tableH - 1
        val scroll = v.procScroll
        for (i in 0 until rowsAvail) {
            val rowIdx = scroll + i
            val row = v.procRows.getOrNull(rowIdx) ?: break
            val ry = y + 1 + i
            val selected = rowIdx == v.procSel
            val style = when {
                selected -> Style(Fg.TEXT, Bg.SEL, bold = true)
                i % 2 == 1 -> Style(Fg.TEXT, Bg.SOFT)
                else -> Style(Fg.TEXT)
            }
            buf.fill(0, ry, v.cols, 1, ' ', Style(bg = style.bg))
            buf.put(1, ry, FrameBuf.clip(row.displayName, nameW), style)
            buf.put(xPid, ry, row.pid.toString().takeLast(7), style)
            if (showUser) buf.put(xUser, ry, FrameBuf.clip(row.user ?: "—", 8), style)
            if (showState) {
                val stateStyle = when (row.state) {
                    ProcessState.ZOMBIE -> Style(Fg.BAD, style.bg, bold = true)
                    ProcessState.RUNNING -> Style(Fg.OK, style.bg)
                    ProcessState.STOPPED -> Style(Fg.WARN, style.bg)
                    else -> Style(Fg.DIM, style.bg)
                }
                buf.put(xState, ry, row.state.name.lowercase().take(8), stateStyle)
            }
            val cpuStyle = if (selected) style else Style(VFormat.pctRole(row.cpuPct), style.bg, bold = selected)
            buf.put(xCpu, ry, rightPad(Format.number(row.cpuPct, 0) + "%", 7), cpuStyle)
            buf.put(xMem, ry, rightPad(Format.bytes(row.rssBytes.toDouble()), 9), style)
        }
        if (rowsAvail == 0) return
        // When there are fewer rows than space, say so honestly instead of showing a void.
        val shownCount = min(rowsAvail, v.procRows.size - scroll)
        if (shownCount < v.procRows.size && shownCount < rowsAvail && v.procRows.size - scroll < rowsAvail) {
            val ry = y + 1 + shownCount
            if (shownCount > 0 || v.procRows.isNotEmpty()) {
                buf.put(1, ry, "… ${v.procRows.size - scroll - shownCount} more" , Style(Fg.FAINT, dim = true))
            }
        }

        val fy = y + h - 1
        val sortMark = if (v.sortDesc) "▾" else "▴"
        var hint = "${v.procRows.size} shown of ${v.snapshot.processes.size} processes · sort ${v.sortLabel} $sortMark"
        if (v.procFilter.isNotEmpty()) hint += " · filter \"${v.procFilter}\""
        hint += if (v.prompt == Prompt.CONFIRM_KILL) " · type y to confirm, n to cancel"
        else " · k ends the selected process"
        buf.put(1, fy, FrameBuf.clip(hint, v.cols - 2), Style(Fg.DIM))
    }

    private fun rightPad(s: String, w: Int): String {
        val pad = w - FrameBuf.width(s)
        return if (pad <= 0) s else " ".repeat(pad) + s
    }

    // ---------------------------------------------------------------- hardware

    private fun hardware(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        val spec = v.spec
        if (spec == null) {
            val msg = if (v.demo) "Demo machine — synthetic inventory arrives with the first sample"
            else "Waiting for the hardware inventory from the probe…"
            buf.put(2, y + h / 2, msg, Style(Fg.FAINT))
            return
        }
        if (h < 4) return
        val listH = h - 1
        val lines = v.hwLines
        val scroll = v.hwScroll.coerceIn(0, (lines.size - listH).coerceAtLeast(0))
        val labelW = (v.cols / 3).coerceIn(8, 34)
        for (i in 0 until listH) {
            val item = lines.getOrNull(scroll + i) ?: break
            val ry = y + i
            val (label, value) = item
            if (label.startsWith("##")) {
                val title = label.substring(2)
                buf.put(1, ry, "▎${FrameBuf.clip(title, v.cols - 4)}", Style(Fg.ACCENT2, bold = true))
                for (cx in 3 + FrameBuf.width(title) until v.cols - 1) buf.put(cx, ry, "─", Style(Fg.FAINT))
            } else {
                buf.put(2, ry, FrameBuf.clip(label, labelW - 1), Style(Fg.DIM))
                buf.put(1 + labelW, ry, FrameBuf.clip(value, v.cols - labelW - 4), Style(Fg.TEXT))
            }
        }
        val last = (scroll + listH).coerceAtMost(lines.size)
        val collected = spec.collectedAtMs
        val stamp = if (collected > 0) java.time.Instant.ofEpochMilli(collected).toString().take(19).replace('T', ' ') else "unknown"
        buf.put(1, y + h - 1, FrameBuf.clip("lines ${scroll + 1}-$last of ${lines.size} · inventory collected $stamp", v.cols - 2), Style(Fg.DIM))
    }

    // ---------------------------------------------------------------- history

    private fun history(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        if (h < 5) return
        // Tab bar.
        var tx = 1
        for ((i, tab) in TuiState.HISTORY_TABS.withIndex()) {
            val title = tab.first.second
            val label = " $title "
            val style = if (i == v.historyTab) Style(Fg.TEXT, Bg.SEL, bold = true) else Style(Fg.DIM)
            buf.put(tx, y, label, style)
            tx += FrameBuf.width(label) + 1
        }
        val range = TuiState.HISTORY_RANGE_LABELS[v.historyRangeIdx]
        placeRight(buf, y, v.cols, listOf(
            "range $range" to Style(Fg.TEXT, bold = true),
            "  ·  PgUp/PgDn changes it" to Style(Fg.FAINT)
        ))

        val hist = v.history
        if (hist == null) {
            val msg = if (v.demo) "Demo machine — history is not recorded"
            else "Reading history from ${v.dataDir}…"
            buf.put(2, y + (h - 1) / 2, msg, Style(Fg.FAINT))
            return
        }
        if (hist.points.isEmpty()) {
            val msg = "No history yet — Pulse keeps every sample from its first run"
            buf.put(2, y + (h - 1) / 2, msg, Style(Fg.FAINT))
            return
        }
        val axisW = 10
        val graphY = y + 1
        val graphH = h - 3
        val gw = v.cols - axisW - 3
        val nonNull = hist.points.map { it.second }.filter { !it.isNaN() }
        val vmax = if (hist.kind == VKind.PCT) 100.0 else null
        areaChart(buf, axisW + 2, graphY, gw, graphH, nonNull, hist.kind, hist.role, vmax)
        if (nonNull.isNotEmpty()) {
            val top = vmax ?: nonNull.max()
            buf.put(1, graphY, FrameBuf.clip(fmtAxis(top, hist.kind), axisW), Style(Fg.FAINT))
            buf.put(1, graphY + graphH - 1, FrameBuf.clip(fmtAxis(nonNull.min(), hist.kind), axisW), Style(Fg.FAINT))
        }
        // Time axis.
        val axisY = y + h - 2
        val n = hist.points.size
        val ticks = min(5, n)
        for (t in 0 until ticks) {
            val idx = if (ticks == 1) n - 1 else t * (n - 1) / (ticks - 1)
            val label = timeLabel(hist.points[idx].first, hist.rangeSec)
            val tx2 = (axisW + 2 + (if (n == 1) 0 else idx * gw / (n - 1).coerceAtLeast(1)) - FrameBuf.width(label) / 2)
                .coerceIn(1, v.cols - FrameBuf.width(label) - 1)
            buf.put(tx2, axisY, label, Style(Fg.FAINT))
        }
        val stats = if (nonNull.isEmpty()) "no numeric points in range" else
            "now ${fmtAxis(nonNull.last(), hist.kind)} · avg ${fmtAxis(nonNull.average(), hist.kind)}" +
                " · min ${fmtAxis(nonNull.min(), hist.kind)} · max ${fmtAxis(nonNull.max(), hist.kind)}" +
                " · ${hist.points.size} points @ ${hist.res} s"
        buf.put(1, y + h - 1, FrameBuf.clip(stats, v.cols - 2), Style(Fg.DIM))
    }

    private fun fmtAxis(v: Double, kind: VKind): String = when (kind) {
        VKind.PCT -> Format.percent(v, 0)
        VKind.BYTES -> Format.bytes(v)
        VKind.BPS -> Format.bytesPerSecond(v)
        VKind.CELSIUS -> "${Format.number(v, 0)} °C"
        VKind.COUNT -> Format.number(v, 0)
    }

    private val tickFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val tickFormatLong = DateTimeFormatter.ofPattern("MM-dd HH:mm")

    private fun timeLabel(tSec: Long, rangeSec: Long): String {
        val dt = Instant.ofEpochSecond(tSec).atZone(ZoneId.systemDefault())
        return if (rangeSec > 86_400) tickFormatLong.format(dt) else tickFormat.format(dt)
    }

    // ---------------------------------------------------------------- help

    private fun help(buf: FrameBuf, v: TuiView, y: Int, h: Int) {
        val left = listOf(
            "1 - 6 / Tab" to "switch screens",
            "Shift-Tab" to "previous screen",
            "↑ ↓ PgUp PgDn" to "move selection, scroll",
            "← →" to "cycle history series / sort",
            "/" to "filter processes",
            "k" to "end selected process (asks)",
            "c m i n" to "sort by cpu / mem / pid / name"
        )
        val right = listOf(
            "p" to "pause sampling",
            "r" to "sample rate 1 → 2 → 5 s",
            "t" to "dark / light theme",
            "Ctrl-L" to "force redraw",
            "?" to "this help",
            "q / Ctrl-C" to "quit and restore the terminal"
        )
        val rowH = 2
        val startY = y + 1
        for ((i, pair) in left.withIndex()) {
            val ry = startY + i * rowH
            if (ry + 1 >= y + h - 3) break
            keyRow(buf, 2, ry, pair)
        }
        for ((i, pair) in right.withIndex()) {
            val ry = startY + i * rowH
            if (ry + 1 >= y + h - 3) break
            keyRow(buf, v.cols / 2 + 1, ry, pair)
        }
        val aboutY = y + h - 4
        if (aboutY > startY) {
            buf.fill(1, aboutY - 1, v.cols - 2, 1, '─', Style(Fg.FAINT))
            buf.put(2, aboutY, FrameBuf.clip("Pulse ${v.version} · ${v.probeNote}", v.cols - 4), Style(Fg.ACCENT, bold = true))
            buf.put(2, aboutY + 1, FrameBuf.clip("history in ${v.dataDir} · MIT licensed · no telemetry leaves this machine", v.cols - 4), Style(Fg.DIM))
        }
    }

    private fun keyRow(buf: FrameBuf, x: Int, y: Int, pair: Pair<String, String>) {
        buf.put(x, y, pair.first, Style(Fg.ACCENT, bold = true))
        buf.put(x + 16, y, pair.second, Style(Fg.TEXT))
    }
}
