package dev.pulse.app.ui

import dev.pulse.app.Screen
import dev.pulse.app.ToastKind
import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import dev.pulse.core.alerts.Comparator
import dev.pulse.core.alerts.Severity
import dev.pulse.core.demo.ScenarioLibrary
import dev.pulse.core.model.Format
import dev.pulse.core.model.Provenance
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------- specs

internal fun Screens.specs(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    val spec = app.spec
    page(g, p, box, s, "Specifications", spec?.let { "${it.hostname} · collected ${java.time.Instant.ofEpochMilli(it.collectedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0)}" } ?: "Hardware and firmware", phone)
    val area = contentStart(box, phone)
    if (spec == null) {
        emptyState(g, p, area, s, "Specifications unavailable", "The probe could not read SMBIOS / platform identity.", "Serial numbers are masked by default.")
        return
    }
    val cols = if (phone) 1 else 2
    val gap = 14f * s
    val cw = (area.w - gap * (cols - 1)) / cols
    var x = area.x
    var y = area.y
    var col = 0
    var rowMax = 0f
    for (section in spec.sections) {
        val rowsH = section.rows.size * 30f * s
        val h = 38f * s + rowsH + 12f * s
        if (y + h > area.bottom + 2f * s && col == 0 && !phone) {
            // Continue in the second column instead of clipping.
            col = 1
            x = area.x + cw + gap
            y = area.y
        }
        val sb = Box(x, y, cw, h)
        val inner = card(g, p, sb, s, section.title, null, p.accent)
        var yy = inner.y + 2f * s
        for (row in section.rows) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, row.label, inner.x, yy + 8f * s)
            val valueColor = when (row.provenance) {
                Provenance.ESTIMATED -> p.warn
                Provenance.DERIVED -> p.info
                Provenance.REPORTED -> p.textPrimary
                Provenance.MEASURED -> p.textPrimary
            }
            val font = Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s)
            Draw.text(g, font, valueColor, Draw.truncate(g, font, row.value, inner.w * 0.62f), inner.x + inner.w * 0.36f, yy + 8f * s)
            if (row.sensitive) {
                Draw.textRight(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary, "masked", inner.right, yy + 8f * s)
            }
            yy += 30f * s
        }
        rowMax = max(rowMax, h)
        if (col == 0 && !phone) {
            y += h + gap
            if (y > area.bottom - 80f * s) { col = 1; x = area.x + cw + gap; y = area.y }
        } else {
            y += h + gap
        }
    }
    // The column flow above is simple; a note makes the provenance legend explicit.
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
        "Measured = read from the device · Reported = firmware claim · Estimated = model, never a precise value.",
        area.x, area.bottom + 14f * s)
}

// ---------------------------------------------------------------- history

internal fun Screens.history(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "History", "Cross-day retention: 10 s for 24 h, 60 s for 7 d, 15 min for 90 d", phone)
    val area = contentStart(box, phone)
    val ranges = listOf(300L to "5 min", 3600L to "1 h", 86_400L to "24 h", 7 * 86_400L to "7 d")
    var x = area.x
    for ((sec, label) in ranges) {
        val w = (Fonts.width(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), label) + 22f * s)
        val b = Box(x, area.y, w, 26f * s)
        val active = app.historyRangeSec == sec
        Draw.chip(g, p, b, label, if (active) p.accent else p.textSecondary, s)
        hit(b, "Show $label") { app.historyRangeSec = sec }
        x += w + 8f * s
    }
    val chartY = area.y + 40f * s
    val chartH = if (phone) 250f * s else min(430f * s, (area.bottom - chartY - 210f * s).coerceAtLeast(260f * s))
    val chartBox = Box(area.x, chartY, area.w, chartH)
    val inner = card(g, p, chartBox, s, "CPU, memory and network", timeLabels(app.historyRangeSec).firstOrNull(), p.accent)
    val seconds = app.historyRangeSec
    var cpu = if (seconds > 400) app.storeHistory("cpu.total.pct", seconds, 160) else app.seriesHistory("cpu.total.pct", seconds, 160)
    var mem = if (seconds > 400) app.storeHistory("mem.used.bytes", seconds, 160) else app.seriesHistory("mem.used.bytes", seconds, 160)
    val memTotal = app.snapshot.value("mem.total.bytes") ?: 1.0
    // Normalise memory to percent so both series share one honest 0–100 axis.
    val memPct = FloatArray(mem.size) { i -> if (mem[i].isFinite()) (mem[i] / memTotal * 100).toFloat() else Float.NaN }
    val net = if (seconds > 400) app.storeHistory("net.rx.rate", seconds, 160) else app.seriesHistory("net.rx.rate", seconds, 160)
    val netMax = max(1.0, maxNonNull(net))
    val netPct = FloatArray(net.size) { i -> if (net[i].isFinite()) (net[i] / netMax * 100).toFloat() else Float.NaN }
    Draw.chart(g, p, Box(inner.x, inner.y, inner.w, inner.h - 18f * s), listOf(
        Draw.Series("CPU", p.accent, cpu),
        Draw.Series("Memory", p.accent2, memPct),
        Draw.Series("Network", p.accent3, netPct)
    ), 100.0, s, labels = timeLabels(seconds))
    var lx = inner.x
    for ((name, color) in listOf("CPU" to p.accent, "Memory %" to p.accent2, "Network %" to p.accent3)) {
        Draw.line(g, color, lx, inner.bottom - 2f * s, lx + 14f * s, inner.bottom - 2f * s, 2.5f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary, name, lx + 20f * s, inner.bottom + 2f * s)
        lx += 86f * s
    }

    val tiers = listOf(
        Triple("1 s", "RAM ring · last hour", "volatile"),
        Triple("10 s", "24 hours", "raw segments"),
        Triple("60 s", "7 days", "rolled up ×6"),
        Triple("900 s", "90 days", "rolled up ×15")
    )
    val notes = listOf(
        "No interpolation across gaps" to "a missing sample stays missing",
        "Origin is part of the key" to "devices are never averaged together",
        "Import is idempotent" to "re-importing a segment cannot double-count",
        "Every bundle is checksummed" to "each entry carries a SHA-256"
    )
    fun retention(b: Box) {
        val ci = card(g, p, b, s, "Retention", "resolution · window · on disk", p.info)
        val rh = ci.h / tiers.size.coerceAtLeast(1)
        for ((i, tier) in tiers.withIndex()) {
            val (res, desc, note) = tier
            val top = ci.y + rh * i
            Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 11.5f * s), p.textPrimary, res, ci.x, top + rh * 0.46f)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary, desc, ci.x + 58f * s, top + rh * 0.46f)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary, note, ci.right, top + rh * 0.46f)
            if (i < tiers.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), ci.x, top + rh - 2f * s, ci.right, top + rh - 2f * s)
        }
    }
    fun integrity(b: Box) {
        val ci = card(g, p, b, s, "Data integrity", "rules the store enforces", p.ok)
        val rh = ci.h / notes.size.coerceAtLeast(1)
        for ((i, note) in notes.withIndex()) {
            val top = ci.y + rh * i
            Draw.dot(g, p.ok, ci.x + 3f * s, top + rh * 0.34f, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, note.first, ci.x + 14f * s, top + rh * 0.34f + 3f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, note.second, ci.x + 14f * s, top + rh * 0.34f + 17f * s)
        }
    }
    val rowsY = chartY + chartH + 14f * s
    if (phone) {
        if (rowsY > area.bottom - 180f * s) return
        val retH = 168f * s
        retention(Box(area.x, rowsY, area.w, retH))
        val integrityTop = rowsY + retH + 12f * s
        if (integrityTop < area.bottom - 100f * s) integrity(Box(area.x, integrityTop, area.w, area.bottom - integrityTop))
    } else if (rowsY < area.bottom - 140f * s) {
        val rowH = area.bottom - rowsY - 4f * s
        retention(Box(area.x, rowsY, area.w * 0.5f - 7f * s, rowH))
        integrity(Box(area.x + area.w * 0.5f + 7f * s, rowsY, area.w * 0.5f - 7f * s, rowH))
    }
}

// ---------------------------------------------------------------- insights

internal fun Screens.insights(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Insights", "Rule-based, evidence-first. Nothing is guessed.", phone)
    val area = contentStart(box, phone)
    val list = app.insights
    if (list.isEmpty()) {
        emptyState(g, p, area, s, "Nothing to report yet", "Insights appear after a few samples.")
        return
    }
    val gap = 14f * s
    val cols = if (phone) 1 else if (list.size > 3) 2 else 1
    val cw = (area.w - gap * (cols - 1)) / cols
    var y = area.y
    var rowH = 0f
    for ((i, insight) in list.withIndex()) {
        val col = i % cols
        if (col == 0 && i > 0) y += rowH + gap
        val color = when (insight.severity) {
            Severity.CRITICAL -> p.danger
            Severity.WARN -> p.warn
            Severity.INFO -> p.info
        }
        val body = Box(area.x + col * (cw + gap), y, cw, 0f)
        // Measure the wrapped height before drawing the card.
        val tmp = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val gm = tmp.createGraphics()
        Fonts.hints(gm)
        gm.font = Fonts.derive(Fonts.display, Font.PLAIN, 11f * s)
        val lines = wrapLines(gm, insight.detail, cw - 32f * s)
        gm.dispose()
        val h = 40f * s + lines.size * 16f * s + 44f * s + 10f * s
        rowH = max(rowH, h)
        val b = Box(body.x, body.y, cw, h)
        val inner = card(g, p, b, s, null, null, color)
        Draw.dot(g, color, inner.x + 4f * s, inner.y + 8f * s, 4f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 14f * s), p.textPrimary, insight.title, inner.x + 16f * s, inner.y + 12f * s)
        Draw.chip(g, p, Box(inner.right - 58f * s, inner.y - 1f * s, 58f * s, 18f * s), insight.severity.name, color, s)
        var yy = inner.y + 32f * s
        for (line in lines.take(4)) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary, line, inner.x + 16f * s, yy)
            yy += 16f * s
        }
        val evidence = insight.evidence.take(2).joinToString(" · ")
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
            Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), evidence, inner.w - 28f * s), inner.x + 16f * s, yy + 6f * s)
        val actionText = insight.action
        if (actionText != null) {
            val ab = Box(inner.x + 16f * s, b.bottom - 30f * s, 128f * s, 24f * s)
            Draw.button(g, p, ab, actionText, s, primary = insight.severity != Severity.INFO)
            hit(ab, actionText) {
                when (insight.series?.substringBefore('.') ?: "") {
                    "cpu", "thermal" -> app.navigate(Screen.CPU)
                    "mem" -> app.navigate(Screen.MEMORY)
                    "gpu" -> app.navigate(Screen.GPU)
                    "vol", "disk" -> app.navigate(Screen.STORAGE)
                    "power" -> app.navigate(Screen.SETTINGS)
                    else -> app.navigate(Screen.HISTORY)
                }
            }
        }
    }
    if (list.size == 1 && list[0].id == "all.nominal") {
        val top = y + rowH + gap
        if (top < area.bottom - 110f * s) {
            checksCard(g, p, Box(area.x, top, area.w, area.bottom - top), s, phone)
        }
    }
}

/**
 * The "nothing is wrong" insight used to leave most of the page empty. Showing the checks that ran
 * makes the claim testable: every tile is a measured value, not a decorative illustration.
 */
private fun Screens.checksCard(g: Graphics2D, p: Palette, box: Box, s: Float, phone: Boolean) {
    val inner = card(g, p, box, s, "Checks evaluated", "current sample", p.ok)
    val used = app.snapshot.value("mem.used.bytes")
    val total = app.snapshot.value("mem.total.bytes")
    val swapUsed = app.snapshot.value("mem.swap.used.bytes")
    val swapTotal = app.snapshot.value("mem.swap.total.bytes")
    val gpuUsed = app.snapshot.value("gpu.0.mem.used.bytes")
    val gpuTotal = app.snapshot.value("gpu.0.mem.total.bytes")
    val volKeys = app.snapshot.readings.keys.filter { it.startsWith("vol.") && it.endsWith(".used.pct") }
    val volPct = volKeys.mapNotNull { app.snapshot.value(it) }.maxOrNull()
    val diskTemps = app.snapshot.readings.keys.filter { it.startsWith("disk.") && it.endsWith(".temp.c") }
        .mapNotNull { app.snapshot.value(it) }
    val netErrKeys = app.snapshot.readings.keys.filter {
        it.startsWith("net.") && (it.endsWith(".rx.errors") || it.endsWith(".tx.errors")) && !it.startsWith("net.total.")
    }
    val netErrVals = netErrKeys.mapNotNull { app.snapshot.value(it) }
    val netErr = if (netErrVals.isEmpty()) null else netErrVals.sum()
    val throttle = app.snapshot.value("thermal.throttle.active")
    fun ratioState(v: Double?, warn: Double): Int = when {
        v == null -> -1
        v >= warn -> 0
        else -> 1
    }
    fun plainState(ok: Boolean?): Int = when (ok) { null -> -1; true -> 1; false -> 0 }
    val cpu = app.snapshot.value("cpu.total.pct")
    val memPct = if (used != null && total != null && total > 0) used / total * 100 else null
    val swapPct = if (swapUsed != null && swapTotal != null && swapTotal > 0) swapUsed / swapTotal * 100 else null
    val gpuPct = if (gpuUsed != null && gpuTotal != null && gpuTotal > 0) gpuUsed / gpuTotal * 100 else null
    val checks = listOf(
        Check("CPU load", cpu?.let { Format.percent(it, 1) } ?: "not reported", ratioState(cpu, 85.0)),
        Check("Memory used", memPct?.let { Format.percent(it, 0) } ?: "not reported", ratioState(memPct, 85.0)),
        Check("Swap used", swapPct?.let { Format.percent(it, 0) } ?: "not reported", ratioState(swapPct, 50.0)),
        Check("Package temperature", app.snapshot.value("cpu.temp.pkg.c")?.let { Format.temperature(it) } ?: "not reported",
            ratioState(app.snapshot.value("cpu.temp.pkg.c"), 85.0)),
        Check("Throttling", when {
            throttle == null -> "not reported"
            throttle >= 0.5 -> "active"
            else -> "none"
        }, plainState(throttle?.let { it < 0.5 })),
        Check("GPU temperature", app.snapshot.value("gpu.0.temp.c")?.let { Format.temperature(it) } ?: "not reported",
            ratioState(app.snapshot.value("gpu.0.temp.c"), 85.0)),
        Check("GPU memory", gpuPct?.let { Format.percent(it, 0) } ?: "not reported", ratioState(gpuPct, 90.0)),
        Check("Busiest volume", volPct?.let { Format.percent(it, 0) } ?: "no volumes", ratioState(volPct, 90.0)),
        Check("Disk temperature", diskTemps.maxOrNull()?.let { Format.temperature(it) } ?: "no sensor",
            ratioState(diskTemps.maxOrNull(), 70.0)),
        Check("Network errors", netErr?.let { if (it > 0) "${Format.number(it, 0)}/s" else "none" } ?: "not reported",
            plainState(netErr?.let { it <= 0.0 })),
        Check("Processes sampled", Format.number(app.processes.size.toDouble(), 0), 2),
        Check("Series read", Format.number(app.snapshot.availableCount.toDouble(), 0), 2)
    )
    val cols = if (phone) 2 else 3
    val rows = (checks.size + cols - 1) / cols
    val tileGap = 10f * s
    val tw = (inner.w - tileGap * (cols - 1)) / cols
    val th = (inner.h - tileGap * (rows - 1)) / rows.coerceAtLeast(1)
    for ((i, check) in checks.withIndex()) {
        val col = i % cols
        val row = i / cols
        val b = Box(inner.x + col * (tw + tileGap), inner.y + row * (th + tileGap), tw, th)
        g.color = p.alpha(if (check.state == 0) p.warn else if (check.state == 1) p.ok else p.textTertiary, 0.055)
        g.fill(RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 10f, 10f))
        val accent = when (check.state) { 0 -> p.warn; 1 -> p.ok; 2 -> p.info; else -> p.textTertiary }
        Draw.dot(g, accent, b.x + 10f * s, b.y + 14f * s, 3f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary,
            Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), check.name, b.w - 24f * s),
            b.x + 20f * s, b.y + 17f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, (if (b.h > 120f * s) 22f else 17f) * s), p.textPrimary,
            Draw.truncate(g, Fonts.derive(Fonts.mono, Font.BOLD, (if (b.h > 120f * s) 22f else 17f) * s), check.value, b.w - 20f * s),
            b.x + 10f * s, b.y + b.h * 0.62f)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), accent,
            when (check.state) { 0 -> "outside band"; 1 -> "within band"; 2 -> "measured"; else -> "unavailable" },
            b.x + 10f * s, b.bottom - 9f * s)
    }
}

private fun wrapLines(g: Graphics2D, text: String, maxWidth: Float): List<String> {
    val out = ArrayList<String>()
    var line = StringBuilder()
    for (word in text.split(' ')) {
        val candidate = if (line.isEmpty()) word else "$line $word"
        if (g.fontMetrics.stringWidth(candidate) > maxWidth && line.isNotEmpty()) {
            out += line.toString()
            line = StringBuilder(word)
        } else {
            if (line.isNotEmpty()) line.append(' ')
            line.append(word)
        }
    }
    if (line.isNotEmpty()) out += line.toString()
    return out
}

// ---------------------------------------------------------------- alerts

internal fun Screens.alerts(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Alerts", "Hysteresis prevents storms: fire and clear thresholds are separate", phone)
    val area = contentStart(box, phone)
    val rules = AppStateRules.rules
    val gap = 14f * s
    val leftW = if (phone) area.w else area.w * 0.58f
    val leftBox = Box(area.x, area.y, leftW, if (phone) min(500f * s, area.h) else area.h)
    val inner = card(g, p, leftBox, s, "Rules", "${rules.count { it.enabled }} enabled", p.warn)
    val rowH = (inner.h - 8f * s) / rules.size.coerceAtLeast(1)
    for ((ri, rule) in rules.withIndex()) {
        val top = inner.y + 2f * s + rowH * ri
        val active = app.activeAlerts.any { it.ruleId == rule.id }
        val color = if (active) p.danger else p.textTertiary
        val current = app.snapshot.value(rule.seriesKey)
        Draw.dot(g, color, inner.x + 4f * s, top + 16f * s, 3f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11.5f * s), p.textPrimary, rule.label, inner.x + 16f * s, top + 19f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
            "${rule.comparator.name} ${Format.number(rule.threshold, 1)} · for ${rule.forSec}s · clear ${rule.clearSec}s",
            inner.x + 16f * s, top + 38f * s)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.BOLD, 11f * s), if (current != null) p.textPrimary else p.textTertiary,
            current?.let { Format.number(it, 1) } ?: "—", inner.right - 52f * s, top + 19f * s)
        if (active) Draw.chip(g, p, Box(inner.right - 52f * s, top + 26f * s, 48f * s, 16f * s), "FIRING", p.danger, s)
        val tg = Box(inner.right - 42f * s, top + 5f * s, 32f * s, 18f * s)
        Draw.toggle(g, p, tg, rule.enabled)
        hit(tg, "Toggle ${rule.label}") { app.notify("Rule editing arrives in 1.0.1; the bundled rule set is fixed", ToastKind.INFO) }
        if (!phone) {
            Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary,
                Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), rule.seriesKey, inner.w - 84f * s),
                inner.x + 16f * s, top + 58f * s)
        }
        val frac = when (rule.comparator) {
            Comparator.GT -> (current ?: 0.0) / rule.threshold.coerceAtLeast(1e-9)
            Comparator.LT -> 1.0 - (current ?: 0.0) / rule.threshold.coerceAtLeast(1e-9)
            Comparator.OUTSIDE -> (current ?: 0.0) / rule.threshold.coerceAtLeast(1e-9)
        }
        val barY = top + (if (phone) 52f else 76f) * s
        Draw.progress(g, p, Box(inner.x + 16f * s, barY, inner.w - 84f * s, 6f * s), frac, if (active) p.danger else p.warn)
        if (!phone) {
            val last = app.alertHistory.filter { it.ruleId == rule.id }.maxByOrNull { it.firedAtMs }
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
                if (last != null) "last fired ${java.time.Instant.ofEpochMilli(last.firedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0)}"
                else "not fired in this session",
                inner.x + 16f * s, top + 100f * s)
        }
        if (ri < rules.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.6), inner.x + 16f * s, top + rowH - 4f * s, inner.right, top + rowH - 4f * s)
    }
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary,
        "Active alerts also appear in the tray and the HUD.", inner.x, inner.bottom - 2f * s)
    if (phone) {
        val policyTop = area.y + 512f * s
        if (policyTop < area.bottom - 100f * s) {
            val nInner = card(g, p, Box(area.x, policyTop, area.w, area.bottom - policyTop), s, "Notification policy", null, p.info)
            val lines = listOf(
                "Quiet hours" to "suppress firing, never the active state",
                "Acknowledge" to "keeps the event, stops badge count",
                "Tray" to "one badge, no toast loop",
                "Toasts" to "one per rule per session, never per tick",
                "Storm guard" to "hysteresis plus a 30 s minimum between events",
                "Persistence" to "events survive a restart; active state is recomputed"
            )
            val rh = nInner.h / lines.size.coerceAtLeast(1)
            val tf = Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s)
            val df = Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s)
            for ((i, line) in lines.withIndex()) {
                val top = nInner.y + rh * i
                Draw.dot(g, p.info, nInner.x + 2f * s, top + rh * 0.55f, 2f * s)
                Draw.text(g, tf, p.textPrimary, line.first, nInner.x + 12f * s, top + rh * 0.68f)
                val detailX = nInner.x + 12f * s + Fonts.width(g, tf, line.first) + 10f * s
                val room = nInner.right - detailX
                if (room > 20f * s) {
                    Draw.text(g, df, p.textTertiary, Draw.truncate(g, df, line.second, room), detailX, top + rh * 0.68f)
                }
                if (i < lines.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.4), nInner.x, top + rh - 1f * s, nInner.right, top + rh - 1f * s)
            }
        }
        return
    }
    val rightX = area.x + leftW + gap
    val rightW = area.w - leftW - gap
    val eventBox = Box(rightX, area.y, rightW, area.h * 0.58f)
    val eInner = card(g, p, eventBox, s, "Recent events", null, p.danger)
    val events = app.alertHistory
    if (events.isEmpty()) {
        emptyState(g, p, eInner, s, "No alerts in this session",
            "A quiet machine produces no events — this is a measurement, not a promise.",
            "The engine has evaluated ${rules.size} rules on ${app.snapshot.readings.size} series.")
    } else {
        val rh = min(38f * s, eInner.h / events.take(8).size.coerceAtLeast(1))
        for ((i, e) in events.take(8).withIndex()) {
            val top = eInner.y + rh * i
            val color = if (e.active) p.danger else p.ok
            Draw.dot(g, color, eInner.x + 3f * s, top + 8f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, e.label, eInner.x + 14f * s, top + 11f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
                java.time.Instant.ofEpochMilli(e.firedAtMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0).toString(),
                eInner.right, top + 11f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
                if (e.active) "active now · peak ${Format.number(e.peak, 1)}" else "cleared · peak ${Format.number(e.peak, 1)}",
                eInner.x + 14f * s, top + 23f * s)
        }
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
            "${events.count { it.active }} active · ${events.count { !it.active }} cleared in this session",
            eInner.x, eInner.bottom - 2f * s)
    }
    val event2 = Box(rightX, area.y + area.h * 0.58f + gap, rightW, area.h * 0.42f - gap)
    val nInner = card(g, p, event2, s, "Notification policy", null, p.info)
    val lines = listOf(
        "Quiet hours" to "suppress firing, never the active state",
        "Acknowledge" to "keeps the event, stops badge count",
        "Tray" to "one badge, no toast loop",
        "Toasts" to "one per rule per session, never per tick",
        "Storm guard" to "hysteresis plus a 30 s minimum between events",
        "Persistence" to "events survive a restart; active state is recomputed"
    )
    val nrh = nInner.h / lines.size.coerceAtLeast(1)
    val ntf = Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s)
    val ndf = Fonts.derive(Fonts.display, Font.PLAIN, 9f * s)
    for ((i, line) in lines.withIndex()) {
        val top = nInner.y + nrh * i
        Draw.dot(g, p.info, nInner.x + 2f * s, top + nrh * 0.55f, 2f * s)
        Draw.text(g, ntf, p.textPrimary, line.first, nInner.x + 12f * s, top + nrh * 0.68f)
        val detailX = nInner.x + 12f * s + Fonts.width(g, ntf, line.first) + 10f * s
        val room = nInner.right - detailX
        if (room > 24f * s) {
            Draw.text(g, ndf, p.textTertiary, Draw.truncate(g, ndf, line.second, room), detailX, top + nrh * 0.68f)
        }
        if (i < lines.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.4), nInner.x, top + nrh - 1f * s, nInner.right, top + nrh - 1f * s)
    }
}

/** Rules are exposed read-only to the UI; editing is deliberately deferred to 1.0.1. */
private object AppStateRules {
    val rules = dev.pulse.app.AppState.defaultRules()
}

// ---------------------------------------------------------------- settings

internal fun Screens.settings(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Settings", "Appearance, sampling, privacy and demo data", phone)
    val area = contentStart(box, phone)
    val gap = 16f * s
    val colW = if (phone) area.w else (area.w - gap) / 2
    var y = area.y

    val appearance = card(g, p, Box(area.x, y, colW, 210f * s), s, "Appearance", null, p.accent)
    var yy = appearance.y + 4f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, "Theme", appearance.x, yy + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), "Dark is the default; light is a full token set, not an inversion.", appearance.w - 96f * s), appearance.x, yy + 22f * s)
    val themeBtn = Box(appearance.right - 84f * s, yy, 84f * s, 26f * s)
    Draw.button(g, p, themeBtn, if (app.dark) "Dark" else "Light", s)
    hit(themeBtn, "Switch theme") { app.toggleTheme() }
    yy += 42f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, "Density", appearance.x, yy + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), "Compact rows for small laptops and the process table.", appearance.w - 52f * s), appearance.x, yy + 22f * s)
    val tg = Box(appearance.right - 40f * s, yy + 2f * s, 32f * s, 18f * s)
    Draw.toggle(g, p, tg, app.compactDensity)
    hit(tg, "Toggle compact density") { app.setDensity(!app.compactDensity) }
    yy += 42f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, "HUD", appearance.x, yy + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), "A small always-on-top strip with CPU, memory and network.", appearance.w - 52f * s), appearance.x, yy + 22f * s)
    val tg2 = Box(appearance.right - 40f * s, yy + 2f * s, 32f * s, 18f * s)
    Draw.toggle(g, p, tg2, app.showHud)
    hit(tg2, "Toggle HUD") { app.showHud = !app.showHud }

    val sampling = card(g, p, Box(area.x, y + 210f * s + gap, colW, 190f * s), s, "Sampling", null, p.accent2)
    yy = sampling.y + 4f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, "Interval", sampling.x, yy + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, "Fast enough to be live, slow enough to be free.", sampling.x, yy + 22f * s)
    for ((i, ms) in listOf(500L, 1000L, 2000L, 5000L).withIndex()) {
        val b = Box(sampling.x + i * 66f * s, yy + 30f * s, 58f * s, 24f * s)
        val active = app.sampleMs == ms
        Draw.chip(g, p, b, if (ms < 1000) "${ms}ms" else "${ms / 1000}s", if (active) p.accent2 else p.textSecondary, s)
        hit(b, "Sample every $ms ms") { app.setSamplingInterval(ms) }
    }
    yy += 68f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary, "Alerts", sampling.x, yy + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, "Evaluated in-process, never uploaded.", sampling.x, yy + 22f * s)
    val tg3 = Box(sampling.right - 40f * s, yy + 2f * s, 32f * s, 18f * s)
    Draw.toggle(g, p, tg3, app.alertsEnabled)
    hit(tg3, "Toggle alerts") { app.alertsEnabled = !app.alertsEnabled }
    yy += 38f * s
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, "Pulse itself stays under 1 % CPU at 1 Hz on a modern machine.", sampling.x, yy + 8f * s)

    if (phone) {
        val privacyTop = area.y + 416f * s
        if (privacyTop < area.bottom - 120f * s) {
            val privacy = card(g, p, Box(area.x, privacyTop, area.w, area.bottom - privacyTop), s, "Privacy", null, p.ok)
            val points = listOf(
                "No account, no telemetry, no analytics SDK.",
                "History never leaves this device unless you export it.",
                "Serial numbers are masked until revealed.",
                "Process command lines are stored only in the local action log."
            )
            var yy3 = privacy.y + 6f * s
            for (t in points) {
                Draw.dot(g, p.ok, privacy.x + 3f * s, yy3 + 2f * s, 2.5f * s)
                Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, t,
                    Box(privacy.x + 14f * s, yy3 - 8f * s, privacy.w - 14f * s, 28f * s), 13f * s, 2)
                yy3 += 26f * s
            }
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "Local data", privacy.x, yy3 + 12f * s)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textSecondary,
                Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), app.dataDir.toString(), privacy.w),
                privacy.x, yy3 + 26f * s)
            val d1 = Box(privacy.x, privacy.bottom - 32f * s, privacy.w * 0.5f - 4f * s, 28f * s)
            Draw.button(g, p, d1, "Data & Sync", s)
            hit(d1, "Open Data & Sync") { app.navigate(Screen.DATA) }
            val d2 = Box(privacy.x + privacy.w * 0.5f + 4f * s, privacy.bottom - 32f * s, privacy.w * 0.5f - 4f * s, 28f * s)
            Draw.button(g, p, d2, "Diagnostics", s)
            hit(d2, "Open Diagnostics") { app.navigate(Screen.DIAGNOSTICS) }
        }
    } else {
        val demo = card(g, p, Box(area.x + colW + gap, area.y, colW, 268f * s), s, "Demo mode", "deterministic, seeded", p.info)
        Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary,
            "Demo data is generated, never mixed with live readings. Switching a scenario starts a new synthetic machine.",
            Box(demo.x, demo.y + 4f * s, demo.w - 118f * s, 30f * s), 13f * s, 2)
        var yy2 = demo.y + 44f * s
        for (sc in ScenarioLibrary.all) {
            val b = Box(demo.x, yy2, demo.w, 24f * s)
            val active = app.demoMode && app.scenario.id == sc.id
            if (active) {
                g.color = p.alpha(p.info, 0.10)
                g.fill(RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 7f, 7f))
            }
            Draw.dot(g, if (active) p.info else p.textTertiary, b.x + 6f * s, b.cy, 3f * s)
            Draw.text(g, Fonts.derive(Fonts.display, if (active) Font.BOLD else Font.PLAIN, 10.5f * s), p.textPrimary, sc.title, b.x + 18f * s, b.cy + 4f * s)
            hit(b, "Load ${sc.title}") { app.pickScenario(sc.id) }
            yy2 += 26f * s
        }
        val liveBtn = Box(demo.right - 110f * s, demo.y + 6f * s, 94f * s, 24f * s)
        Draw.button(g, p, liveBtn, "Use live data", s, primary = app.demoMode)
        hit(liveBtn, "Leave demo mode") { app.setDemo(false) }

        val privacy = card(g, p, Box(area.x + colW + gap, area.y + 284f * s, colW, 190f * s), s, "Privacy", null, p.ok)
        val points = listOf(
            "No account, no telemetry, no analytics SDK.",
            "History never leaves this device unless you export it.",
            "Serial numbers are masked until revealed.",
            "Process command lines are stored only in the local action log."
        )
        var yy3 = privacy.y + 6f * s
        for (t in points) {
            Draw.dot(g, p.ok, privacy.x + 3f * s, yy3 + 2f * s, 2.5f * s)
            Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, t,
                Box(privacy.x + 14f * s, yy3 - 8f * s, privacy.w - 14f * s, 28f * s), 13f * s, 2)
            yy3 += 26f * s
        }
        val about = Box(privacy.x, privacy.bottom - 30f * s, privacy.w, 24f * s)
        Draw.button(g, p, about, "Open Diagnostics", s)
        hit(about, "Open Diagnostics") { app.navigate(Screen.DIAGNOSTICS) }

        val storage = card(g, p, Box(area.x + colW + gap, area.y + 486f * s, colW, area.bottom - area.y - 486f * s), s, "Local storage", null, p.info)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "DATA DIRECTORY", storage.x, storage.y + 6f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
            Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), app.dataDir.toString(), storage.w), storage.x, storage.y + 20f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "STORE", storage.x, storage.y + 42f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary, app.statsLabel(), storage.x, storage.y + 56f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "FOLDER BACKUP", storage.x, storage.y + 78f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textSecondary,
            Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), app.backupPath.ifBlank { app.dataDir.resolve("backups").toString() }, storage.w),
            storage.x, storage.y + 92f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary,
            Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), "Retention: 10 s for 24 h · 60 s for 7 d · 15 min for 90 d. Export is always explicit.", storage.w),
            storage.x, storage.y + 112f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary,
            "Nothing is uploaded. Bundles are ordinary files you can move by hand.", storage.x, storage.y + 128f * s)
        val ds = Box(storage.x, storage.bottom - 28f * s, 140f * s, 26f * s)
        Draw.button(g, p, ds, "Manage data", s)
        hit(ds, "Open Data & Sync") { app.navigate(Screen.DATA) }

        val keysTop = sampling.bottom + gap
        if (keysTop < area.bottom - 120f * s) {
            val keys = card(g, p, Box(area.x, keysTop, colW, area.bottom - keysTop), s, "Keyboard", "global bindings", p.textSecondary)
            val bindings = listOf(
                "Ctrl K" to "Command palette",
                "1 – 5" to "Jump to Overview, CPU, Memory, Network, Processes",
                "Space" to "Pause or resume sampling",
                "T" to "Switch dark and light",
                "Esc" to "Close the palette or an overlay",
                "←" to "Back from a detail screen"
            )
            var ky = keys.y + 8f * s
            for ((key, what) in bindings) {
                Draw.keycap(g, p, Box(keys.x, ky - 1f * s, 62f * s, 19f * s), key, s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary, what, keys.x + 74f * s, ky + 13f * s)
                ky += 34f * s
            }
        }
    }
}

// ---------------------------------------------------------------- data & sync

internal fun Screens.dataAndSync(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Data & Sync", "One format, three transports. Your storage, never ours.", phone)
    val area = contentStart(box, phone)
    val gap = 16f * s
    val colW = if (phone) area.w else (area.w - gap) / 2

    val exportBox = card(g, p, Box(area.x, area.y, colW, 190f * s), s, "Manual bundle", null, p.accent)
    Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary,
        "An immutable, checksummed archive of the last seven days. AES-256-GCM with PBKDF2 when a key is set.",
        Box(exportBox.x, exportBox.y + 4f * s, exportBox.w, 42f * s), 14f * s, 3)
    var by = exportBox.y + 56f * s
    for ((label, action) in listOf(
        "Export 7-day bundle" to { app.notify(app.exportBundle(7), if (app.statsLabel() == "no local store") ToastKind.WARN else ToastKind.OK) },
        "Export 30-day bundle" to { app.notify(app.exportBundle(30), ToastKind.OK) }
    )) {
        val b = Box(exportBox.x, by, 150f * s, 28f * s)
        Draw.button(g, p, b, label, s, primary = by == exportBox.y + 56f * s)
        hit(b, label, action)
        by += 36f * s
    }
    Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary, app.statsLabel(), exportBox.x, exportBox.bottom - 4f * s)

    val backup = card(g, p, Box(area.x + (if (phone) 0f else colW + gap), area.y + (if (phone) 202f * s else 0f), colW, if (phone) 170f * s else 190f * s), s, "Folder backup", null, p.accent2)
    Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary,
        "Write a bundle into a folder you already back up. Pulse keeps the last seven and deletes nothing else.",
        Box(backup.x, backup.y + 4f * s, backup.w, 42f * s), 14f * s, 3)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textSecondary,
        Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), app.backupPath.ifBlank { app.dataDir.resolve("backups").toString() }, backup.w), backup.x, backup.y + 50f * s)
    val bb = Box(backup.x, backup.y + 62f * s, 120f * s, 28f * s)
    Draw.button(g, p, bb, "Back up now", s, primary = true)
    hit(bb, "Create a folder backup") { app.notify(app.backupNow(), ToastKind.OK) }

    val remoteY = area.y + (if (phone) 384f * s else 206f * s)
    val remoteH = if (phone) area.bottom - remoteY else 320f * s
    val remote = card(g, p, Box(area.x, remoteY, colW, remoteH), s, "Remote sync", null, p.accent3)
    Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary,
        "WebDAV or any S3-compatible bucket. Credentials stay in the OS secret store; Pulse has no server.",
        Box(remote.x, remote.y + 4f * s, remote.w, 30f * s), 14f * s, 2)
    var ry = remote.y + 42f * s
    val kvs = listOf(
        "Transport" to app.remoteKind,
        "Endpoint" to app.remoteUrl.ifBlank { "not configured" },
        "Account" to app.remoteUser.ifBlank { "not configured" },
        "Status" to app.syncStatus
    )
    for ((k, v) in kvs) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, k, remote.x, ry + 8f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
            Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), v, remote.w - 80f * s), remote.x + 76f * s, ry + 8f * s)
        ry += if (phone) 22f * s else 24f * s
    }
    val sb = Box(remote.x, ry + 8f * s, 110f * s, 28f * s)
    Draw.button(g, p, sb, "Sync now", s, primary = true)
    hit(sb, "Sync with the configured remote") { app.notify(app.syncNow()) }
    app.lastSyncReport?.let { report ->
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary, report.summary(),
            remote.x + 120f * s, ry + 26f * s)
    }

    val wireItems = listOf(
        "Segments" to (".pseg headers are 84 bytes: magic, version, origin UUID, resolution, range, CRC." to "immutable · append-only"),
        "Bundles" to (".pulsez is a zip64 container with manifest.json and a SHA-256 per entry." to "self-describing"),
        "Envelope" to ("Encrypted bundles start with PULSEZ1; the key never leaves the device." to "AES-256-GCM · PBKDF2"),
        "Merge" to ("Origin is part of the primary key, so two machines are never averaged." to "idempotent by design")
    )

    if (phone) {
        val wireTop = remote.bottom - 46f * s
        if (wireTop > remote.y + 170f * s) {
            Draw.line(g, p.alpha(p.glassBorder, 0.7), remote.x, wireTop - 8f * s, remote.right, wireTop - 8f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 8.5f * s), p.textTertiary, "WHAT CROSSES THE WIRE", remote.x, wireTop)
            val wf = Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s)
            Draw.text(g, wf, p.textSecondary, "Segments .pseg · Bundles .pulsez", remote.x, wireTop + 13f * s)
            Draw.text(g, wf, p.textSecondary, "Envelope AES-256-GCM · Merge by origin", remote.x, wireTop + 25f * s)
        }
    } else {
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
            "1.0 has no background sync: every transfer is an explicit press.", remote.x, remote.bottom - 4f * s)
        val encTop = remoteY + 336f * s
        if (encTop < area.bottom - 90f * s) {
            val enc = card(g, p, Box(area.x, encTop, colW, area.bottom - encTop), s, "Envelope & schedule", null, p.info)
            val encLines = listOf(
                "Encryption" to "AES-256-GCM, PBKDF2-HMAC-SHA256 with 600 000 iterations.",
                "Key handling" to "The passphrase is never stored; losing it loses the bundle.",
                "Conflict rule" to "Segments merge by origin and range; equal ranges must be byte-identical.",
                "Schedule" to "Manual in 1.0. Opt-in interval sync arrives in 1.0.1."
            )
            val rh = enc.h / encLines.size.coerceAtLeast(1)
            for ((i, line) in encLines.withIndex()) {
                val top = enc.y + rh * i
                Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10f * s), p.textPrimary, line.first, enc.x, top + rh * 0.36f)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary,
                    Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), line.second, enc.w),
                    enc.x, top + rh * 0.36f + 14f * s)
                if (i < encLines.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), enc.x, top + rh - 2f * s, enc.right, top + rh - 2f * s)
            }
        }
        val right = Box(area.x + colW + gap, area.y + 206f * s, colW, area.bottom - area.y - 206f * s)
        val wireH = min(360f * s, right.h - 130f * s)
        val tInner = card(g, p, Box(right.x, right.y, right.w, wireH), s, "What crosses the wire", "format first, transport second", p.info)
        val rh = tInner.h / wireItems.size.coerceAtLeast(1)
        for ((i, item) in wireItems.withIndex()) {
            val top = tInner.y + rh * i
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10.5f * s), p.textPrimary, item.first, tInner.x, top + 14f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary, item.second.second, tInner.right, top + 14f * s)
            val lines = wrapLines(g.also { it.font = Fonts.derive(Fonts.display, Font.PLAIN, 10f * s) }, item.second.first, tInner.w)
            var ly = top + 34f * s
            for (line in lines.take(3)) {
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, line, tInner.x, ly)
                ly += 14f * s
            }
            if (i < wireItems.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), tInner.x, top + rh - 4f * s, tInner.right, top + rh - 4f * s)
        }

        val verTop = right.y + wireH + gap
        val ver = card(g, p, Box(right.x, verTop, right.w, right.bottom - verTop), s, "Verification", "checksums before merge", p.ok)
        val verify = listOf(
            "Each entry" to "SHA-256 in manifest.json; a mismatch rejects the whole bundle.",
            "Each segment" to "84-byte header carries magic, version, origin, range and CRC.",
            "Each release" to "GPG signature over SHA256SUMS when a key is present."
        )
        val vrh = ver.h / verify.size.coerceAtLeast(1)
        for ((i, line) in verify.withIndex()) {
            val top = ver.y + vrh * i
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s), p.textPrimary, line.first.uppercase(), ver.x, top + 11f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary,
                Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), line.second, ver.w),
                ver.x, top + 24f * s)
            if (i < verify.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), ver.x, top + vrh - 2f * s, ver.right, top + vrh - 2f * s)
        }
    }
}

// ---------------------------------------------------------------- diagnostics

internal fun Screens.diagnostics(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Diagnostics", "What Pulse can see, what it cannot, and what it just did", phone)
    val area = contentStart(box, phone)
    val gap = 16f * s
    val colW = if (phone) area.w else (area.w - gap) / 2
    val status = card(g, p, Box(area.x, area.y, colW, 170f * s), s, "Probe", null, p.ok)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), p.textPrimary, app.probeNote, status.x, status.y + 14f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary,
        "${app.snapshot.hostname.ifBlank { "unknown host" }} · ${app.snapshot.platform}", status.x, status.y + 32f * s)
    Draw.progress(g, p, Box(status.x, status.y + 48f * s, status.w, 6f * s), app.coveragePct / 100.0, if (app.coveragePct > 70) p.ok else p.warn)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textPrimary, "${Format.percent(app.coveragePct, 1)} of catalogue available", status.x, status.y + 70f * s)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
        "tick ${Format.number(app.lastTickCostMs, 2)} ms · ${if (app.paused) "paused" else "sampling ${app.sampleMs} ms"}", status.x, status.y + 86f * s)

    val caps = card(g, p, Box(area.x + (if (phone) 0f else colW + gap), area.y + (if (phone) 182f * s else 0f), colW, 170f * s), s, "Guarantees", null, p.info)
    val lines = listOf(
        "Unavailable is a state" to "missing data is named, never zeroed",
        "No fabricated trends" to "gaps break the line",
        "Process safety" to "pid + start time, logged action"
    )
    var yy = caps.y + 4f * s
    for ((a, b) in lines) {
        Draw.dot(g, p.info, caps.x + 3f * s, yy + 6f * s, 2.5f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, a, caps.x + 14f * s, yy + 9f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, b, caps.x + 14f * s, yy + 22f * s)
        yy += 34f * s
    }

    val actionsY = area.y + (if (phone) 364f * s else 182f * s)
    val items = if (app.actions.isNotEmpty()) {
        app.actions.take(if (phone) 4 else 8).map { Quad(it.label, it.detail, it.ok, it.atMs) }
    } else {
        app.recentActions().take(if (phone) 4 else 8).map {
            Quad("${it.action} ${it.name}", it.result, it.result.contains("ended", true) || it.result.contains("priority", true), 0L)
        }
    }
    fun actionRows(inner: Box, list: List<Quad>) {
        if (list.isEmpty()) {
            Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary,
                "No process actions have been taken. Pulse writes every attempt here, successful or not.",
                inner, 16f * s, 4)
            return
        }
        var ay = inner.y + 2f * s
        for (item in list) {
            Draw.dot(g, if (item.ok) p.ok else p.danger, inner.x + 3f * s, ay + 6f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textPrimary,
                Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), item.label, inner.w - 74f * s), inner.x + 14f * s, ay + 9f * s)
            if (item.atMs > 0) {
                Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary,
                    java.time.Instant.ofEpochMilli(item.atMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0).toString(),
                    inner.right, ay + 9f * s)
            }
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
                Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), item.detail, inner.w - 20f * s), inner.x + 14f * s, ay + 22f * s)
            ay += if (phone) 28f * s else 34f * s
        }
    }

    if (phone) {
        val actionsH = (if (items.isEmpty()) 140f else 50f + items.size * 28f) * s
        val aBox = card(g, p, Box(area.x, actionsY, area.w, actionsH), s, "Recent actions", null, p.warn)
        actionRows(aBox, items)
        val gatesTop = actionsY + actionsH + 12f * s
        if (gatesTop < area.bottom - 100f * s) {
            val gates = card(g, p, Box(area.x, gatesTop, area.w, area.bottom - gatesTop), s, "Release gates", null, p.textSecondary)
            val gateLines = listOf(
                "Unit + property tests" to "22/22 core",
                "Headless render" to "4 variants",
                "Sampler soak" to "run at release",
                "Packaging" to "local + CI"
            )
            val rh = gates.h / gateLines.size.coerceAtLeast(1)
            for ((i, gate) in gateLines.withIndex()) {
                val top = gates.y + rh * i
                Draw.dot(g, p.textTertiary, gates.x + 3f * s, top + 9f * s, 2.5f * s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textPrimary, gate.first, gates.x + 14f * s, top + 12f * s)
                Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary, gate.second, gates.right, top + 12f * s)
            }
        }
        return
    }

    val actionsH = (if (items.isEmpty()) 130f else 50f + items.size * 34f).coerceAtMost(330f) * s
    val aBox = card(g, p, Box(area.x, actionsY, colW, actionsH), s, "Recent actions", "never escalated silently", p.warn)
    actionRows(aBox, items)

    val limitsTop = actionsY + actionsH + gap
    if (limitsTop < area.bottom - 90f * s) {
        val limitsH = min(270f * s, area.bottom - limitsTop)
        val limits = card(g, p, Box(area.x, limitsTop, colW, limitsH), s, "Known limits", "named, not hidden", p.danger)
        val limitLines = listOf(
            "Per-process GPU memory" to "absent without a driver helper; no estimate is shown.",
            "SMART on Windows" to "needs an elevated helper; the row reads as unavailable.",
            "Fan and voltage sensors" to "often absent on laptops; Pulse does not infer them.",
            "iOS" to "out of scope. Android is sideload-only in 1.0."
        )
        val rh = 54f * s
        for ((i, line) in limitLines.withIndex()) {
            val top = limits.y + 6f * s + rh * i
            Draw.dot(g, p.danger, limits.x + 3f * s, top + 7f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textPrimary, line.first, limits.x + 14f * s, top + 10f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
                Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), line.second, limits.w - 18f * s),
                limits.x + 14f * s, top + 24f * s)
        }
    }

    val gatesH = 286f * s
    val gates = card(g, p, Box(area.x + colW + gap, actionsY, colW, gatesH), s, "Release gates", null, p.textSecondary)
    val gateLines = listOf(
        Triple("Unit + property tests", "22/22 core tests pass", "run"),
        Triple("Headless render", "every screen at 2 sizes, 2 themes", "rendered"),
        Triple("Sampler soak", "bounded memory, no lost ticks", "at release"),
        Triple("Packaging", "jar, app-image, .deb, tarball here", "partial")
    )
    val grh = gates.h / gateLines.size.coerceAtLeast(1)
    for ((i, gate) in gateLines.withIndex()) {
        val top = gates.y + grh * i
        Draw.dot(g, if (gate.third == "run" || gate.third == "rendered") p.ok else p.textTertiary, gates.x + 3f * s, top + grh * 0.32f, 2.5f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, gate.first, gates.x + 14f * s, top + grh * 0.32f + 3f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, gate.second, gates.x + 14f * s, top + grh * 0.32f + 17f * s)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary, gate.third, gates.right, top + grh * 0.32f + 3f * s)
    }

    val artTop = actionsY + gatesH + gap
    if (artTop < area.bottom - 90f * s) {
        val art = card(g, p, Box(area.x + colW + gap, artTop, colW, area.bottom - artTop), s, "Artifacts", "what exists after this run", p.info)
        val artLines = listOf(
            "Produced here" to "fat jar, app-image, .deb, .tar.gz, SHA256SUMS",
            "Produced by CI" to "MSI/EXE, DMG, RPM and the sideload APK",
            "Verification" to "checksums always; GPG signature when a key is present",
            "Not shipped" to "kernel driver, background service, iOS build"
        )
        val rh = art.h / artLines.size.coerceAtLeast(1)
        for ((i, line) in artLines.withIndex()) {
            val top = art.y + rh * i
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s), p.textSecondary, line.first.uppercase(), art.x, top + 12f * s)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textPrimary,
                Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), line.second, art.w), art.x, top + 26f * s)
            if (i < artLines.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), art.x, top + rh - 2f * s, art.right, top + rh - 2f * s)
        }
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary,
            "Pulse 1.2.0 · dev.pulse.monitor", art.x, art.bottom - 12f * s)
    }
}

private data class Quad(val label: String, val detail: String, val ok: Boolean, val atMs: Long)
private data class Check(val name: String, val value: String, val state: Int)

// ---------------------------------------------------------------- onboarding

internal fun Screens.onboarding(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    Draw.background(g, p, box)
    val page = app.onboardingPage.coerceIn(0, 2)
    val cardW = min(if (phone) box.w - 32f * s else 760f * s, box.w - 40f * s)
    val cardH = min(if (phone) box.h - 40f * s else 540f * s, box.h - 40f * s)
    val cardBox = Box(box.cx - cardW / 2, box.cy - cardH / 2, cardW, cardH)
    Draw.glass(g, p, cardBox, 24f, accentHair = p.accent)
    val pad = if (phone) 24f * s else 44f * s
    val inner = cardBox.inset(pad)
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10f * s), p.textAccent(p), "PULSE", inner.x, inner.y + 12f * s)
    val titles = listOf("See the machine,\nnot a guess.", "What Pulse can see\non this device.", "Make it yours.")
    val bodies = listOf(
        "A hardware spec sheet and a live monitor in one quiet window. Every number is read from the system and labelled with how it was obtained.",
        "CPU, memory, GPU, disks, network, thermals and processes. When a sensor is missing, Pulse says so instead of drawing a zero.",
        "Optional: start with the session, keep a small always-on-top HUD, and allow a signed helper later for SMART and per-process GPU data. Nothing is required."
    )
    val titleY = inner.y + 54f * s
    val lines = titles[page].split('\n')
    var ty = titleY
    for (line in lines) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, (if (phone) 28f else 34f) * s), p.textPrimary, line, inner.x, ty)
        ty += (if (phone) 34f else 42f) * s
    }
    Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 13f * s), p.textSecondary, bodies[page],
        Box(inner.x, ty + 12f * s, inner.w * 0.82f, 100f * s), 21f * s, 5)

    // A small honest preview, not a marketing illustration.
    val pv = Box(inner.x, inner.bottom - (if (phone) 190f else 168f) * s, inner.w, (if (phone) 120f else 128f) * s)
    if (page == 1) {
        val pc = card(g, p, pv, s, "Live preview", "this device", p.accent)
        val cpu = valueOr("cpu.total.pct")
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 28f * s), p.textPrimary, if (cpu.isFinite()) Format.percent(cpu, 0) else "—", pc.x, pc.y + 22f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, "CPU now", pc.x, pc.y + 38f * s)
        Draw.sparkline(g, p, Box(pc.x + pc.w * 0.34f, pc.y, pc.w * 0.64f, pc.h - 8f * s), values("cpu.total.pct", 60, 60), p.accent, s, 100.0)
    } else if (page == 0) {
        val pc = card(g, p, pv, s, null, null, p.accent2)
        val items = listOf("No account" to p.ok, "No telemetry" to p.ok, "Local history" to p.info)
        var x = pc.x + 8f * s
        for ((t, c) in items) {
            Draw.dot(g, c, x, pc.cy, 3f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary, t, x + 10f * s, pc.cy + 4f * s)
            x += 120f * s
        }
    } else {
        val pc = card(g, p, pv, s, null, null, p.ok)
        val rows = listOf("Start with session" to false, "Tray icon" to true, "Elevated helper" to false)
        var yy = pc.y + 8f * s
        for ((label, on) in rows) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, label, pc.x + 8f * s, yy + 8f * s)
            val tg = Box(pc.right - 48f * s, yy, 32f * s, 18f * s)
            Draw.toggle(g, p, tg, on)
            hit(tg, "Toggle $label") { app.notify("Preference saved (demo)", ToastKind.OK) }
            yy += 28f * s
        }
    }

    val back = Box(inner.x, inner.bottom - 34f * s, 84f * s, 28f * s)
    if (page > 0) {
        Draw.button(g, p, back, "Back", s)
        hit(back, "Previous page") { app.onboardingPage = page - 1 }
    }
    val primary = Box(inner.right - 150f * s, inner.bottom - 34f * s, 150f * s, 28f * s)
    Draw.button(g, p, primary, if (page < 2) "Continue" else "Start monitoring", s, primary = true)
    hit(primary, if (page < 2) "Continue" else "Start") {
        if (page < 2) app.onboardingPage = page + 1 else {
            app.showOnboarding = false
            app.navigate(Screen.OVERVIEW)
            app.start()
        }
    }
    val skip = Box(inner.right - 220f * s, inner.bottom - 34f * s, 60f * s, 28f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, "Skip", skip.x + 8f * s, skip.y + 18f * s)
    hit(skip, "Skip onboarding") { app.showOnboarding = false; app.navigate(Screen.OVERVIEW); app.start() }

    // Page dots.
    val dotsY = cardBox.bottom - 16f * s
    for (i in 0..2) {
        Draw.dot(g, if (i == page) p.accent else p.alpha(p.textTertiary, 0.35), cardBox.cx + (i - 1) * 14f * s, dotsY, 3f * s)
    }
}

private fun Palette.textAccent(p: Palette): Color = p.accent
