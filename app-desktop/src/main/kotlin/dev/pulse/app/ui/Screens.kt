package dev.pulse.app.ui

import dev.pulse.app.AppState
import dev.pulse.app.ProcessSort
import dev.pulse.app.Screen
import dev.pulse.app.ToastKind
import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.ProcessSample
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Region(val box: Box, val tip: String, val onClick: () -> Unit)

/**
 * Paints one screen into an arbitrary rectangle. The same code runs in the live window and in the
 * headless PNG harness, which is the only way UI defects are found without a display.
 */
class Screens(internal val app: AppState) {

    val regions = ArrayList<Region>(64)

    fun paint(g: Graphics2D, p: Palette, box: Box, scale: Float, phone: Boolean = false) {
        regions.clear()
        Fonts.hints(g)
        when (app.screen) {
            Screen.ONBOARDING -> onboarding(g, p, box, scale, phone)
            Screen.OVERVIEW -> overview(g, p, box, scale, phone)
            Screen.CPU -> cpu(g, p, box, scale, phone)
            Screen.MEMORY -> memory(g, p, box, scale, phone)
            Screen.GPU -> gpu(g, p, box, scale, phone)
            Screen.STORAGE -> storage(g, p, box, scale, phone)
            Screen.NETWORK -> network(g, p, box, scale, phone)
            Screen.PROCESSES -> processes(g, p, box, scale, phone)
            Screen.PROCESS_DETAIL -> processDetail(g, p, box, scale, phone)
            Screen.SPECS -> specs(g, p, box, scale, phone)
            Screen.HISTORY -> history(g, p, box, scale, phone)
            Screen.INSIGHTS -> insights(g, p, box, scale, phone)
            Screen.ALERTS -> alerts(g, p, box, scale, phone)
            Screen.SETTINGS -> settings(g, p, box, scale, phone)
            Screen.DATA -> dataAndSync(g, p, box, scale, phone)
            Screen.DIAGNOSTICS -> diagnostics(g, p, box, scale, phone)
            Screen.TRAY -> trayAndHud(g, p, box, scale, phone)
        }
    }

    fun hit(box: Box, tip: String, onClick: () -> Unit) {
        regions += Region(box, tip, onClick)
    }

    // ---------------------------------------------------------------- shared parts

    internal fun page(g: Graphics2D, p: Palette, box: Box, s: Float, title: String, subtitle: String, phone: Boolean) {
        val pad = if (phone) 16f else 26f
        val head = if (phone) 30f else 38f
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, (if (phone) 26f else 30f) * s), p.textPrimary, title, box.x + pad, box.y + head * s)
        val subFont = Fonts.derive(Fonts.display, Font.PLAIN, 12f * s)
        Draw.text(g, subFont, p.textSecondary, subtitle, box.x + pad, box.y + (head + 20) * s)
        val chipW = 92f * s
        val chipH = 24f * s
        val chipX = box.right - pad - chipW
        val chipBox = Box(chipX, box.y + (head - 20) * s, chipW, chipH)
        val label = when {
            app.paused -> "Paused"
            app.demoMode -> "Demo"
            else -> "Live"
        }
        val color = when {
            app.paused -> app.palette.warn
            app.demoMode -> app.palette.info
            else -> app.palette.ok
        }
        Draw.pill(g, p, chipBox, label, color, p.alpha(color, 0.12), s, p.alpha(color, 0.35))
        Draw.dot(g, color, chipBox.x - 12f * s, chipBox.cy, 3f * s)
    }

    internal fun contentStart(box: Box, phone: Boolean): Box {
        val pad = if (phone) 16f else 26f
        return Box(box.x + pad, box.y + (if (phone) 70f else 86f), box.w - pad * 2, box.h - (if (phone) 70f else 86f) - (if (phone) 12f else 22f))
    }

    internal fun card(g: Graphics2D, p: Palette, box: Box, s: Float, title: String? = null, hint: String? = null, accent: Color? = null): Box {
        Draw.glass(g, p, box, Draw.R_CARD, accentHair = accent)
        if (title != null) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 13f * s), p.textPrimary, title, box.x + 16f * s, box.y + 24f * s)
        }
        if (hint != null) {
            Draw.textRight(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, hint, box.right - 16f * s, box.y + 24f * s)
        }
        return Box(box.x + 16f * s, box.y + (if (title != null) 38f * s else 12f * s), box.w - 32f * s, box.h - (if (title != null) 50f * s else 24f * s))
    }

    internal fun hero(
        g: Graphics2D, p: Palette, box: Box, s: Float,
        title: String, value: String, unit: String, chip: String, chipColor: Color,
        spark: FloatArray, maxOverride: Double?, accent: Color, valueSize: Float = 36f, onClick: () -> Unit
    ) {
        Draw.glass(g, p, box, 18f, accentHair = accent)
        hit(box, "$title $value $unit", onClick)
        val x = box.x + 18f * s
        val vf = Fonts.derive(Fonts.display, Font.BOLD, valueSize * s)
        val uf = Fonts.derive(Fonts.display, Font.PLAIN, (if (valueSize < 30f) 11f else 12f) * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 12f * s), p.textSecondary, title, x, box.y + 26f * s)
        Draw.chip(g, p, Box(box.right - 16f * s - 52f * s, box.y + 14f * s, 52f * s, 19f * s), chip, chipColor, s)
        val baseline = box.y + (if (valueSize < 30f) 64f else 72f) * s
        Draw.text(g, vf, p.textPrimary, value, x, baseline)
        val vw = Fonts.width(g, vf, value)
        val unitX = x + vw + 4f * s
        val unitRoom = (box.right - 14f * s) - unitX
        if (unitRoom > 8f * s) {
            Draw.text(g, uf, p.textTertiary, Draw.truncate(g, uf, unit, unitRoom), unitX, baseline - 1f * s)
        }
        if (box.h > 96f * s) {
            Draw.sparkline(g, p, Box(box.x + 16f * s, box.y + box.h - 58f * s, box.w - 32f * s, 40f * s), spark, accent, s, maxOverride)
        }
    }

    internal fun emptyState(g: Graphics2D, p: Palette, box: Box, s: Float, title: String, reason: String, fix: String? = null) {
        val icon = Box(box.cx - 22f * s, box.y + box.h * 0.24f, 44f * s, 44f * s)
        val c = p.alpha(p.textTertiary, 0.6)
        g.color = p.alpha(p.textTertiary, 0.10)
        g.fill(Ellipse2D.Float(icon.x, icon.y, icon.w, icon.h))
        g.color = c
        g.stroke = BasicStroke(1.6f * s)
        g.draw(Ellipse2D.Float(icon.x + 12f * s, icon.y + 12f * s, 20f * s, 20f * s))
        g.drawLine((icon.x + 18 * s).toInt(), (icon.y + 18 * s).toInt(), (icon.x + 26 * s).toInt(), (icon.y + 26 * s).toInt())
        Draw.textCenter(g, Fonts.derive(Fonts.display, Font.BOLD, 13f * s), p.textPrimary, title, box.cx, icon.bottom + 22f * s)
        Draw.textCenter(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary, reason, box.cx, icon.bottom + 40f * s)
        if (fix != null) {
            Draw.textCenter(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, fix, box.cx, icon.bottom + 56f * s)
        }
    }

    internal fun values(series: String, seconds: Long = 60, points: Int = 96): FloatArray = app.seriesHistory(series, seconds, points)

    internal fun timeLabels(seconds: Long): List<String> = when {
        seconds <= 120 -> listOf("2 min ago", "90 s", "60 s", "30 s", "now")
        seconds <= 3600 -> listOf("1 h ago", "45 min", "30 min", "15 min", "now")
        seconds <= 86_400 -> listOf("24 h ago", "18 h", "12 h", "6 h", "now")
        else -> listOf("7 d ago", "5 d", "3 d", "1 d", "now")
    }

    internal fun stateOf(series: String): MetricState = app.snapshot.reading(series).state

    internal fun valueOr(series: String, fallback: Double = Double.NaN): Double = app.snapshot.value(series) ?: fallback

    internal fun fmtBytes(series: String, fallback: String = "—"): String {
        val v = app.snapshot.value(series) ?: return fallback
        return Format.bytes(v)
    }

    internal fun statColumn(g: Graphics2D, p: Palette, box: Box, s: Float, label: String, value: String, sub: String? = null, color: Color? = null) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, label.uppercase(), box.x, box.y + 10f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 15f * s), color ?: p.textPrimary, value, box.x, box.y + 30f * s)
        if (sub != null) Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, sub, box.x, box.y + 45f * s)
    }

    internal fun scaleOf(box: Box, phone: Boolean): Float =
        if (phone) 0.95f else min(1.18f, max(0.74f, min(box.w / 1440f, box.h / 900f) * 1.06f))

    internal fun isPhone(box: Box): Boolean = box.w < 720f

    internal fun toast(g: Graphics2D, p: Palette, box: Box, s: Float) {
        val t = app.toast ?: return
        val font = Fonts.derive(Fonts.display, Font.BOLD, 11f * s)
        g.font = font
        val w = (g.fontMetrics.stringWidth(t.message) + 34f * s).coerceAtMost(box.w - 40f * s)
        val b = Box(box.right - w - 24f * s, box.bottom - 56f * s, w, 36f * s)
        Draw.glass(g, p, b, 10f, strong = true)
        val color = when (t.kind) {
            ToastKind.OK -> p.ok
            ToastKind.WARN -> p.warn
            ToastKind.ERROR -> p.danger
            ToastKind.INFO -> p.info
        }
        Draw.dot(g, color, b.x + 14f * s, b.cy, 3.5f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), t.message, b.w - 34f * s), b.x + 26f * s, b.cy + 4f * s)
    }

    // ---------------------------------------------------------------- overview

    private fun overview(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
        val s = scaleOf(box, phone)
        val host = app.snapshot.hostname.ifBlank { app.scenario.hostname }
        page(g, p, box, s, "Overview", "$host · ${app.probeNote}", phone)
        val area = contentStart(box, phone)
        if (phone) {
            overviewPhone(g, p, area, s)
            return
        }
        val gap = 16f * s
        val heroH = 148f * s
        val cols = 4
        val heroW = (area.w - gap * (cols - 1)) / cols
        val cpu = valueOr("cpu.total.pct")
        val memUsed = valueOr("mem.used.bytes")
        val memTotal = valueOr("mem.total.bytes")
        // Prefer the aggregate if the probe provides it; otherwise sum the real interfaces.
        // Never print 0 bit/s for "no interface reported": unavailable and idle are different.
        val netRx = netRate("rx")
        val netTx = netRate("tx")
        val gpu = app.snapshot.value("gpu.0.util.pct")
        val memPct = if (memTotal > 0 && memUsed.isFinite()) memUsed / memTotal * 100 else Double.NaN

        hero(g, p, Box(area.x, area.y, heroW, heroH), s, "CPU", if (cpu.isFinite()) Format.number(cpu, 0) else "—", "%",
            if (cpu.isFinite() && cpu > 85) "HIGH" else "NORMAL", if (cpu.isFinite() && cpu > 85) p.warn else p.ok,
            values("cpu.total.pct", 60, 56), 100.0, p.accent) { app.navigate(Screen.CPU) }
        hero(g, p, Box(area.x + (heroW + gap), area.y, heroW, heroH), s,
            "Memory", if (memUsed.isFinite()) Format.bytes(memUsed) else "—",
            if (memTotal > 0) "of ${Format.bytes(memTotal)}" else "unavailable",
            if (memPct.isFinite() && memPct > 85) "TIGHT" else "OK", if (memPct.isFinite() && memPct > 85) p.warn else p.ok,
            values("mem.used.bytes", 60, 56), if (memTotal > 0) memTotal else null, p.accent2) { app.navigate(Screen.MEMORY) }
        hero(g, p, Box(area.x + (heroW + gap) * 2, area.y, heroW, heroH), s,
            "GPU", if (gpu != null) Format.number(gpu, 0) else "—", if (gpu != null) "%" else "not reported",
            if (gpu == null) "N/A" else if (gpu > 85) "BUSY" else "OK", if (gpu == null) p.textTertiary else p.ok,
            values("gpu.0.util.pct", 60, 56), 100.0, p.info) { app.navigate(Screen.GPU) }
        val netValid = netRx.isFinite() && netTx.isFinite()
        hero(g, p, Box(area.x + (heroW + gap) * 3, area.y, heroW, heroH), s,
            "Network",
            if (netValid) Format.bitsPerSecond(netRx + netTx) else "—",
            if (netValid) "total" else "not reported",
            if (netValid) "LIVE" else "N/A", if (netValid) p.accent3 else p.textTertiary,
            if (netValid) values("net.rx.rate", 60, 56) else FloatArray(56) { Float.NaN }, null, p.accent3) {
                app.navigate(Screen.NETWORK)
            }

        val row2Y = area.y + heroH + gap
        val row2H = 214f * s
        val cpuW = (area.w - gap) * 0.60f
        val cpuBox = Box(area.x, row2Y, cpuW, row2H)
        val cpuInner = card(g, p, cpuBox, s, "CPU by category", "60 s", p.accent)
        // Stacked area: draw three fills as independent lines for honesty; the legend names them.
        val user = values("cpu.user.pct", 60, 90)
        val sys = values("cpu.system.pct", 60, 90)
        val io = values("cpu.iowait.pct", 60, 90)
        val chart = Box(cpuInner.x, cpuInner.y + 4f * s, cpuInner.w, cpuInner.h - 20f * s)
        Draw.chart(g, p, chart, listOf(
            Draw.Series("system", p.accent2, sys),
            Draw.Series("iowait", p.warn, io),
            Draw.Series("user", p.accent, user)
        ), 100.0, s, area = true, grid = true, labels = timeLabels(60), precision = 0)
        var lx = cpuInner.x
        val legend = listOf("User" to p.accent, "System" to p.accent2, "I/O wait" to p.warn)
        for ((name, color) in legend) {
            Draw.line(g, color, lx, cpuInner.bottom - 6f * s, lx + 12f * s, cpuInner.bottom - 6f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, name, lx + 18f * s, cpuInner.bottom - 2f * s)
            lx += 78f * s
        }

        val memBox = Box(area.x + cpuW + gap, row2Y, area.w - cpuW - gap, row2H)
        val memInner = card(g, p, memBox, s, "Memory composition", null, p.accent2)
        val total = valueOr("mem.total.bytes", 0.0)
        val used = valueOr("mem.used.bytes", 0.0)
        val cached = valueOr("mem.cached.bytes", 0.0)
        val free = (total - used).coerceAtLeast(0.0)
        val donut = Box(memInner.x, memInner.y, min(memInner.w * 0.52f, memInner.h * 1.05f), memInner.h - 6f * s)
        Draw.donut(g, p, donut, listOf(
            (used.coerceAtLeast(0.0) / total.coerceAtLeast(1.0)) to p.accent2,
            (cached.coerceAtLeast(0.0) / total.coerceAtLeast(1.0)) to p.alpha(p.accent2, 0.35),
            (free.coerceAtLeast(0.0) / total.coerceAtLeast(1.0)) to p.alpha(p.textTertiary, 0.25)
        ), if (total > 0) Format.percent(used / total * 100, 0) else "—", "used", s)
        val lx2 = donut.right + 10f * s
        val ly = memInner.y + 16f * s
        val rows = listOf("Used" to used, "Cached" to cached, "Free" to free)
        for ((i, row) in rows.withIndex()) {
            Draw.dot(g, listOf(p.accent2, p.alpha(p.accent2, 0.45), p.textTertiary)[i], lx2, ly + i * 30f * s, 3.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, row.first, lx2 + 10f * s, ly + i * 30f * s - 2f * s)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 11f * s), p.textPrimary, Format.bytes(row.second), lx2 + 10f * s, ly + i * 30f * s + 13f * s)
        }

        val row3Y = row2Y + row2H + gap
        val row3H = 166f * s
        val coresW = area.w * 0.40f
        val coresBox = Box(area.x, row3Y, coresW, row3H)
        val coresInner = card(g, p, coresBox, s, "Per-core load", "${app.cores} threads", p.accent)
        val coreVals = app.coreValues()
        val perRow = 8
        val rowsN = (coreVals.size + perRow - 1) / perRow
        val cw = (coresInner.w - 6f * s * (perRow - 1)) / perRow
        val chh = min(66f * s, (coresInner.h - 8f * s * (rowsN - 1)) / rowsN.coerceAtLeast(1))
        for (i in coreVals.indices) {
            val r = i / perRow
            val c = i % perRow
            val b = Box(coresInner.x + c * (cw + 6f * s), coresInner.y + r * (chh + 8f * s), cw, chh)
            Draw.heatCell(g, p, b, coreVals[i].toDouble().takeIf { it.isFinite() } ?: 0.0, p.accent, if (b.h > 34f) "C$i" else null, s)
            if (b.h > 34f) {
                Draw.textCenter(g, Fonts.derive(Fonts.mono, Font.BOLD, 10f * s), p.textPrimary,
                    if (coreVals[i].isFinite()) "${coreVals[i].roundToInt()}" else "—", b.cx, b.y + 15f * s)
            }
        }

        val diskW = area.w * 0.30f
        val diskBox = Box(area.x + coresW + gap, row3Y, diskW, row3H)
        val diskInner = card(g, p, diskBox, s, "Disk throughput", "read + write", p.accent3)
        val readKey = seriesKey("disk.read.rate")
        val writeKey = seriesKey("disk.write.rate")
        val read = readKey?.let { values(it, 60, 72) } ?: FloatArray(72) { Float.NaN }
        val write = writeKey?.let { values(it, 60, 72) } ?: FloatArray(72) { Float.NaN }
        Draw.chart(g, p, Box(diskInner.x, diskInner.y, diskInner.w, diskInner.h - 14f * s), listOf(
            Draw.Series("write", p.accent3, write), Draw.Series("read", p.accent, read)
        ), max(1.0, maxNonNull(read, write)), s, grid = false, labels = emptyList(), precision = 0)
        val dW = writeKey?.let { valueOr(it) } ?: Double.NaN
        val dR = readKey?.let { valueOr(it) } ?: Double.NaN
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
            if (dR.isFinite() && dW.isFinite()) "R ${Format.bytesPerSecond(dR)}   W ${Format.bytesPerSecond(dW)}" else "no disk counters",
            diskInner.x, diskInner.bottom + 2f * s)

        val tempW = area.w - coresW - diskW - gap * 2
        val tempBox = Box(area.x + coresW + diskW + gap * 2, row3Y, tempW, row3H)
        val tempInner = card(g, p, tempBox, s, "Thermals & power", null, p.warn)
        val cpuTemp = app.snapshot.value("cpu.temp.pkg.c") ?: app.snapshot.value("thermal.zone.0.c")
        val gpuTemp = app.snapshot.value("gpu.0.temp.c")
        val g1 = Box(tempInner.x, tempInner.y + 2f * s, tempInner.w / 2 - 4f * s, min(tempInner.h - 16f * s, 104f * s))
        Draw.gauge(g, p, g1, if (cpuTemp != null) (cpuTemp / 100.0) else 0.0, if (cpuTemp != null && cpuTemp > 85) p.danger else p.warn,
            if (cpuTemp != null) Format.temperature(cpuTemp) else "—", "CPU", s)
        Draw.gauge(g, p, Box(tempInner.cx + 4f * s, tempInner.y + 2f * s, tempInner.w / 2 - 4f * s, g1.h),
            if (gpuTemp != null) gpuTemp / 100.0 else 0.0, p.accent2, if (gpuTemp != null) Format.temperature(gpuTemp) else "—", "GPU", s)
        val power = app.snapshot.value("power.system.w") ?: app.snapshot.value("cpu.power.w") ?: app.snapshot.value("power.battery.rate.w")
        val battery = app.snapshot.value("power.battery.pct")
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
            listOfNotNull(power?.let { "Power ${Format.watts(kotlin.math.abs(it))}" }, battery?.let { "Battery ${Format.percent(it, 0)}" }).joinToString("   ").ifBlank { "Power not exposed on this device" },
            tempInner.x, tempInner.bottom + 2f * s)

        val row4Y = row3Y + row3H + gap
        val row4H = area.bottom - row4Y
        if (row4H > 90f * s) {
            val procBox = Box(area.x, row4Y, area.w, row4H)
            val procInner = card(g, p, procBox, s, "Top processes", null, p.info)
            hit(Box(procBox.right - 90f * s, procBox.y + 10f * s, 74f * s, 20f * s), "See all processes") { app.navigate(Screen.PROCESSES) }
            Draw.textRight(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.accent, "See all", procBox.right - 16f * s, procBox.y + 24f * s)
            processTable(g, p, procInner, s, app.processes.take(5), compact = true)
        }
    }

    private fun overviewPhone(g: Graphics2D, p: Palette, area: Box, s: Float) {
        val gap = 12f * s
        val heroW = (area.w - gap) / 2
        val heroH = 124f * s
        val cpu = valueOr("cpu.total.pct")
        val memUsed = valueOr("mem.used.bytes")
        val netRx = netRate("rx")
        val netTx = netRate("tx")
        val netValid = netRx.isFinite() && netTx.isFinite()
        hero(g, p, Box(area.x, area.y, heroW, heroH), s, "CPU", if (cpu.isFinite()) Format.number(cpu, 0) else "—", "%", "NOW", p.ok, values("cpu.total.pct", 60, 36), 100.0, p.accent, valueSize = 24f) { app.navigate(Screen.CPU) }
        hero(g, p, Box(area.x + heroW + gap, area.y, heroW, heroH), s, "Memory", if (memUsed.isFinite()) Format.bytes(memUsed) else "—", "used", "OK", p.ok, values("mem.used.bytes", 60, 36), null, p.accent2, valueSize = 24f) { app.navigate(Screen.MEMORY) }
        hero(g, p, Box(area.x, area.y + heroH + gap, heroW, heroH), s, "Network", if (netValid) Format.bitsPerSecond(netRx + netTx, 0) else "—", if (netValid) "total" else "not reported", if (netValid) "LIVE" else "N/A", if (netValid) p.accent3 else p.textTertiary, if (netValid) values("net.rx.rate", 60, 36) else FloatArray(36) { Float.NaN }, null, p.accent3, valueSize = 24f) { app.navigate(Screen.NETWORK) }
        val gpu = app.snapshot.value("gpu.0.util.pct")
        hero(g, p, Box(area.x + heroW + gap, area.y + heroH + gap, heroW, heroH), s, "GPU", gpu?.let { Format.number(it, 0) } ?: "—", if (gpu != null) "%" else "not reported", if (gpu != null) "NOW" else "N/A", if (gpu != null) p.info else p.textTertiary, values("gpu.0.util.pct", 60, 36), 100.0, p.info, valueSize = 24f) { app.navigate(Screen.GPU) }
        val chartY = area.y + (heroH + gap) * 2
        val chartBox = Box(area.x, chartY, area.w, 176f * s)
        val inner = card(g, p, chartBox, s, "CPU by category", "60 s", p.accent)
        Draw.chart(g, p, Box(inner.x, inner.y, inner.w, inner.h - 6f * s), listOf(
            Draw.Series("system", p.accent2, values("cpu.system.pct", 60, 60)),
            Draw.Series("user", p.accent, values("cpu.user.pct", 60, 60))
        ), 100.0, s, labels = timeLabels(60))
        val procTop = chartY + chartBox.h + 12f * s
        if (area.bottom - procTop > 90f * s) {
            val procBox = Box(area.x, procTop, area.w, area.bottom - procTop)
            val procInner = card(g, p, procBox, s, "Top processes", null, p.info)
            hit(Box(procBox.right - 84f * s, procBox.y + 8f * s, 70f * s, 24f * s), "See all processes") { app.navigate(Screen.PROCESSES) }
            Draw.textRight(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.accent, "See all", procBox.right - 16f * s, procBox.y + 24f * s)
            processTable(g, p, procInner, s, app.processes.take(5), compact = true)
        }
    }

    // ---------------------------------------------------------------- table

    internal fun processTable(g: Graphics2D, p: Palette, box: Box, s: Float, rows: List<ProcessSample>, compact: Boolean = false, clickable: Boolean = true) {
        val rowH = (if (compact) 30f else 34f) * s * (if (app.compactDensity) 0.86f else 1f)
        val nameX = box.x
        val cpuRight = box.x + box.w * 0.62f
        val memRight = box.x + box.w * 0.80f
        val pidRight = box.right
        val headerY = box.y + 10f * s
        val hf = Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s)
        Draw.text(g, hf, p.textTertiary, "PROCESS", nameX, headerY)
        Draw.textRight(g, hf, p.textTertiary, "CPU", cpuRight, headerY)
        Draw.textRight(g, hf, p.textTertiary, "MEMORY", memRight, headerY)
        Draw.textRight(g, hf, p.textTertiary, "PID", pidRight, headerY)
        var y = box.y + 20f * s
        val maxRows = max(1, ((box.h - 24f * s) / rowH).toInt())
        for ((i, proc) in rows.take(maxRows).withIndex()) {
            val rb = Box(box.x - 8f * s, y, box.w + 16f * s, rowH)
            if (i % 2 == 1) {
                g.color = p.alpha(if (p.isDark) Color.WHITE else p.textPrimary, 0.018)
                g.fill(RoundRectangle2D.Float(rb.x, rb.y, rb.w, rb.h, 6f, 6f))
            }
            if (clickable) hit(rb, "${proc.displayName}, ${Format.percent(proc.cpuPct, 1)} CPU") { app.openProcess(proc) }
            val mid = y + rowH * 0.62f
            Draw.dot(g, stateColor(p, proc), box.x + 2f * s, y + rowH / 2f, 2.6f * s)
            val nf = Fonts.derive(Fonts.display, Font.PLAIN, 11.5f * s)
            Draw.text(g, nf, p.textPrimary, Draw.truncate(g, nf, proc.displayName, box.w * 0.46f), box.x + 12f * s, mid)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 11f * s), if (proc.cpuPct > 25) p.warn else p.textPrimary, Format.percent(proc.cpuPct, 1), cpuRight, mid)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 11f * s), p.textSecondary, Format.bytes(proc.rssBytes.toDouble()), memRight, mid)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textTertiary, proc.pid.toString(), pidRight, mid)
            y += rowH
        }
    }

    internal fun stateColor(p: Palette, proc: ProcessSample): Color = when (proc.state) {
        dev.pulse.core.model.ProcessState.RUNNING -> p.ok
        dev.pulse.core.model.ProcessState.SLEEPING -> p.textTertiary
        dev.pulse.core.model.ProcessState.STOPPED -> p.warn
        dev.pulse.core.model.ProcessState.ZOMBIE -> p.danger
        else -> p.textDisabled
    }

    /** First reported series matching [suffix], preferring an aggregate over a per-device counter. */
    internal fun seriesKey(suffix: String): String? = app.resolveSeries(suffix)

    /**
     * Aggregate network rate in bits/s for [dir] (`rx` or `tx`). Sums physical interfaces when the
     * probe reports them per NIC, and returns NaN, not zero, when nothing reports the direction.
     */
    internal fun netRate(dir: String): Double {
        val direct = "net.$dir.rate"
        app.snapshot.value(direct)?.let { return it }
        val keys = app.snapshot.readings.keys.filter {
            it.startsWith("net.") && it.endsWith(".$dir.rate") && !it.startsWith("net.lo.") && app.snapshot.value(it) != null
        }
        if (keys.isEmpty()) return Double.NaN
        val total = keys.firstOrNull { it.startsWith("net.total.") }
        if (total != null) return app.snapshot.value(total) ?: Double.NaN
        return keys.sumOf { app.snapshot.value(it) ?: 0.0 }
    }

    internal fun maxNonNull(vararg arrays: FloatArray): Double {
        var m = 1.0
        for (a in arrays) for (v in a) if (v.isFinite() && v > m) m = v.toDouble()
        return m
    }
}
