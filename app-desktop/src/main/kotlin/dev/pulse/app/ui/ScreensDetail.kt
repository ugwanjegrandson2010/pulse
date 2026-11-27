package dev.pulse.app.ui

import dev.pulse.app.Screen
import dev.pulse.app.ProcessSort
import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import dev.pulse.core.model.Format
import dev.pulse.core.model.ProcessSample
import dev.pulse.platform.ProcessAction
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------- CPU

internal fun Screens.cpu(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "CPU", "${app.cores} logical cores · ${app.probe.hostname}", phone)
    val area = contentStart(box, phone)
    val v = valueOr("cpu.total.pct")
    if (phone) {
        val chart = card(g, p, Box(area.x, area.y, area.w, 180f * s), s, "Utilization", "60 s", p.accent)
        Draw.chart(g, p, Box(chart.x, chart.y, chart.w, chart.h - 4f * s), listOf(
            Draw.Series("CPU", p.accent, values("cpu.total.pct", 60, 80))
        ), 100.0, s, labels = timeLabels(60))
        val cores = card(g, p, Box(area.x, area.y + 192f * s, area.w, area.bottom - area.y - 192f * s), s, "Per-core", null, p.accent)
        coreGrid(g, p, cores, s, 3)
        return
    }
    val gap = 16f * s
    val chartW = area.w * 0.66f
    val chartBox = Box(area.x, area.y, chartW, 276f * s)
    val inner = card(g, p, chartBox, s, "Utilization", "last 60 s · 1 Hz", p.accent)
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 34f * s), p.textPrimary,
        if (v.isFinite()) Format.percent(v, 1) else "Unavailable", inner.x, inner.y + 16f * s)
    if (!v.isFinite()) {
        emptyState(g, p, inner, s, "CPU load is not reported", "No aggregate CPU tick counter was readable.", "On Linux, /proc/stat is required.")
    } else {
        Draw.chart(g, p, Box(inner.x, inner.y + 26f * s, inner.w, inner.h - 52f * s), listOf(
            Draw.Series("user", p.accent, values("cpu.user.pct", 60, 120)),
            Draw.Series("system", p.accent2, values("cpu.system.pct", 60, 120)),
            Draw.Series("iowait", p.warn, values("cpu.iowait.pct", 60, 120))
        ), 100.0, s, labels = timeLabels(60))
        var lx = inner.x
        for ((name, color) in listOf("User" to p.accent, "System" to p.accent2, "I/O wait" to p.warn)) {
            Draw.line(g, color, lx, inner.bottom - 6f * s, lx + 12f * s, inner.bottom - 6f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, name, lx + 18f * s, inner.bottom - 2f * s)
            lx += 78f * s
        }
    }

    val rightX = area.x + chartW + gap
    val rightW = area.w - chartW - gap
    val freqBox = Box(rightX, area.y, rightW, 132f * s)
    val freqInner = card(g, p, freqBox, s, "Frequency", null, p.accent)
    val avg = valueOr("cpu.freq.avg.mhz")
    val maxF = valueOr("cpu.freq.max.mhz")
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 26f * s), p.textPrimary,
        if (avg.isFinite()) Format.frequencyMhz(avg) else "—", freqInner.x, freqInner.y + 22f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary,
        if (maxF.isFinite()) "max ${Format.frequencyMhz(maxF)}" else "max frequency not exposed", freqInner.x, freqInner.y + 40f * s)
    frequencyBars(g, p, Box(freqInner.x, freqInner.y + 48f * s, freqInner.w, freqInner.h - 52f * s), s)

    val tempBox = Box(rightX, area.y + 132f * s + gap, rightW, 128f * s)
    val tempInner = card(g, p, tempBox, s, "Thermals", null, p.warn)
    val pkg = app.snapshot.value("cpu.temp.pkg.c")
    val throttled = app.snapshot.value("thermal.throttle.active")?.let { it >= 0.5 }
        ?: (valueOr("cpu.throttle.pct", 0.0) > 0.0)
    Draw.gauge(g, p, Box(tempInner.x, tempInner.y, tempInner.w * 0.48f, tempInner.h - 4f * s),
        if (pkg != null) pkg / 100.0 else 0.0, if (throttled) p.danger else p.warn,
        if (pkg != null) Format.temperature(pkg) else "—", "package", s)
    val rx = tempInner.x + tempInner.w * 0.52f
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, "THROTTLING", rx, tempInner.y + 8f * s)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 15f * s), if (throttled) p.danger else p.ok,
        if (throttled) "Active" else "No", rx, tempInner.y + 26f * s)
    val ctx = valueOr("cpu.ctxswitch.rate")
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, "CONTEXT SWITCHES", rx, tempInner.y + 46f * s)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), p.textPrimary,
        if (ctx.isFinite()) "${Format.compact(ctx)}/s" else "—", rx, tempInner.y + 62f * s)

    val coresY = area.y + 276f * s + gap
    val coresBox = Box(area.x, coresY, area.w * 0.62f, area.bottom - coresY)
    val coresInner = card(g, p, coresBox, s, "Per-core load", "${app.cores} threads", p.accent)
    coreGrid(g, p, coresInner, s, 4)

    val brkBox = Box(area.x + area.w * 0.62f + gap, coresY, area.w - area.w * 0.62f - gap, area.bottom - coresY)
    val brkInner = card(g, p, brkBox, s, "Breakdown", "share of busy time", p.accent2)
    val rows = listOf("User" to "cpu.user.pct", "System" to "cpu.system.pct", "I/O wait" to "cpu.iowait.pct",
        "IRQ / softirq" to "cpu.irq.pct", "Steal" to "cpu.steal.pct")
    val colors = listOf(p.accent, p.accent2, p.warn, p.info, p.danger)
    val rowH = brkInner.h / rows.size.coerceAtLeast(1)
    for ((i, row) in rows.withIndex()) {
        val val0 = app.snapshot.value(row.second)
        val top = brkInner.y + rowH * i
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary, row.first, brkInner.x, top + rowH * 0.34f)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.BOLD, 11f * s), if (val0 != null) p.textPrimary else p.textTertiary,
            if (val0 != null) Format.percent(val0, 1) else "—", brkInner.right, top + rowH * 0.34f)
        Draw.progress(g, p, Box(brkInner.x, top + rowH * 0.48f, brkInner.w, 6f * s), (val0 ?: 0.0) / 100.0, colors[i])
    }
}

private fun Screens.coreGrid(g: Graphics2D, p: Palette, box: Box, s: Float, perRow: Int) {
    val vals = app.coreValues()
    if (vals.isEmpty()) {
        emptyState(g, p, box, s, "No per-core data", "The probe reports only an aggregate CPU figure.")
        return
    }
    val cols = perRow.coerceAtLeast(1)
    val rows = (vals.size + cols - 1) / cols
    val gap = 8f * s
    val cw = (box.w - gap * (cols - 1)) / cols
    // Fill the card instead of leaving half of it empty: tall tiles carry a live trace.
    val ch = (box.h - gap * (rows - 1)) / rows.coerceAtLeast(1)
    for (i in vals.indices) {
        val r = i / cols
        val c = i % cols
        val b = Box(box.x + c * (cw + gap), box.y + r * (ch + gap), cw, ch)
        val v = vals[i].toDouble().takeIf { it.isFinite() }
        Draw.heatCell(g, p, b, v ?: 0.0, p.accent, null, s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.alpha(p.textPrimary, 0.8), "c$i", b.x + 7f * s, b.y + 13f * s)
        Draw.textCenter(g, Fonts.derive(Fonts.mono, Font.BOLD, (if (ch > 90f * s) 20f else 12f) * s), p.textPrimary,
            if (v == null) "—" else "${v.roundToInt()}%", b.cx, b.y + ch * (if (ch > 90f * s) 0.48f else 0.62f))
        val leaf = app.seriesHistory("cpu.core.$i.pct", 60, 48)
        if (ch > 58f * s) {
            Draw.sparkline(g, p, Box(b.x + 7f * s, b.bottom - (ch * 0.30f).coerceAtMost(46f * s) - 6f * s,
                (b.w - 14f * s).coerceAtLeast(10f), (ch * 0.30f).coerceAtMost(46f * s)), leaf, p.accent, s, 100.0, fill = false)
        }
    }
}

private fun Screens.frequencyBars(g: Graphics2D, p: Palette, box: Box, s: Float) {
    val cores = app.cores.coerceAtLeast(1)
    val vals = FloatArray(cores) { app.snapshot.value("cpu.core.$it.freq.mhz")?.toFloat() ?: Float.NaN }
    val maxF = vals.filter { it.isFinite() }.maxOrNull()?.toDouble() ?: 1.0
    if (vals.none { it.isFinite() }) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, "Per-core frequency not exposed on this device", box.x, box.y + 12f * s)
        return
    }
    val gap = 3f * s
    val bw = (box.w - gap * (cores - 1)) / cores
    for (i in vals.indices) {
        val b = Box(box.x + i * (bw + gap), box.y, bw, box.h)
        Draw.progressV(g, p, b, (vals[i] / maxF).takeIf { it.isFinite() }?.toDouble() ?: 0.0, p.accent)
    }
}



// ---------------------------------------------------------------- memory

internal fun Screens.memory(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Memory", "Physical, cache, swap and pressure", phone)
    val area = contentStart(box, phone)
    val total = valueOr("mem.total.bytes", 0.0)
    val used = valueOr("mem.used.bytes", 0.0)
    val cached = valueOr("mem.cached.bytes", 0.0)
    val available = valueOr("mem.available.bytes", 0.0)
    val swapTotal = valueOr("mem.swap.total.bytes", 0.0)
    val swapUsed = valueOr("mem.swap.used.bytes", 0.0)
    if (phone) {
        val m = card(g, p, Box(area.x, area.y, area.w, 140f * s), s, "Usage", null, p.accent2)
        Draw.donut(g, p, Box(m.x, m.y, m.w * 0.46f, m.h - 6f * s), listOf(
            (used / total.coerceAtLeast(1.0)) to p.accent2,
            (cached / total.coerceAtLeast(1.0)) to p.alpha(p.accent2, 0.35)
        ), if (total > 0) Format.percent(used / total * 100, 0) else "—", "used", s)
        Draw.statColumn(g, p, Box(m.x + m.w * 0.52f, m.y + 8f * s, m.w * 0.48f, 24f * s), s, "Installed", Format.bytes(total))
        Draw.statColumn(g, p, Box(m.x + m.w * 0.52f, m.y + 56f * s, m.w * 0.48f, 24f * s), s, "Available", Format.bytes(available))
        val c = card(g, p, Box(area.x, area.y + 152f * s, area.w, 250f * s), s, "Used over time", "5 min", p.accent2)
        Draw.chart(g, p, Box(c.x, c.y, c.w, c.h - 6f * s), listOf(Draw.Series("used", p.accent2, values("mem.used.bytes", 300, 90))), total, s, labels = timeLabels(300), yFormat = { Format.bytes(it) })
        val swapTop = area.y + 152f * s + 262f * s
        if (swapTop < area.bottom - 110f * s) {
            val si = card(g, p, Box(area.x, swapTop, area.w, area.bottom - swapTop), s, "Swap & pressure", null, p.warn)
            val pressure = app.snapshot.value("mem.pressure.pct")
            val statsPhone = listOf(
                Triple("Swap used", if (swapTotal > 0) "${Format.bytes(swapUsed)} / ${Format.bytes(swapTotal)}" else "None", if (swapTotal > 0) "on disk" else "not configured"),
                Triple("Swap free", if (swapTotal > 0) Format.bytes((swapTotal - swapUsed).coerceAtLeast(0.0)) else "—", "reclaimable"),
                Triple("Pressure", pressure?.let { Format.percent(it, 1) } ?: "not reported", "PSI stall time"),
                Triple("Cached", Format.bytes(cached), "reclaimable cache")
            )
            val tw = (si.w - 8f * s) / 2f
            val th = (si.h - 8f * s) / 2f
            for ((i, row) in statsPhone.withIndex()) {
                val col = i % 2
                val r = i / 2
                val bx = si.x + col * (tw + 8f * s)
                val by = si.y + r * (th + 8f * s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary, row.first.uppercase(), bx, by + 12f * s)
                Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), p.textPrimary,
                    Draw.truncate(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), row.second, tw), bx, by + 31f * s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textSecondary, row.third, bx, by + 44f * s)
            }
        }
        return
    }
    val gap = 16f * s
    val donutBox = Box(area.x, area.y, area.w * 0.34f, 230f * s)
    val dInner = card(g, p, donutBox, s, "Composition", null, p.accent2)
    Draw.donut(g, p, Box(dInner.x, dInner.y, min(dInner.w, dInner.h - 8f * s), dInner.h - 8f * s), listOf(
        (used / total.coerceAtLeast(1.0)) to p.accent2,
        (cached / total.coerceAtLeast(1.0)) to p.alpha(p.accent2, 0.35),
        ((total - used - cached).coerceAtLeast(0.0) / total.coerceAtLeast(1.0)) to p.alpha(p.textTertiary, 0.3)
    ), if (total > 0) Format.percent(used / total * 100, 0) else "—", "used", s)
    val legendX = dInner.x + min(dInner.w, dInner.h - 8f * s) + 8f * s
    if (legendX < dInner.right - 10f * s) {
        val items = listOf("Used" to used, "Cached" to cached, "Free" to (total - used - cached).coerceAtLeast(0.0))
        for ((i, item) in items.withIndex()) {
            Draw.dot(g, listOf(p.accent2, p.alpha(p.accent2, 0.45), p.textTertiary)[i], legendX, dInner.y + 18f * s + i * 34f * s, 3f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary, item.first, legendX + 8f * s, dInner.y + 16f * s + i * 34f * s)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 10f * s), p.textPrimary, Format.bytes(item.second), legendX + 8f * s, dInner.y + 29f * s + i * 34f * s)
        }
    }

    val chartBox = Box(area.x + area.w * 0.34f + gap, area.y, area.w - area.w * 0.34f - gap, 230f * s)
    val cInner = card(g, p, chartBox, s, "Used memory", "5 min", p.accent2)
    if (total <= 0) {
        emptyState(g, p, cInner, s, "Memory is not reported", "The probe could not read a memory map.", "Linux needs /proc/meminfo.")
    } else {
        Draw.chart(g, p, Box(cInner.x, cInner.y, cInner.w, cInner.h - 8f * s), listOf(
            Draw.Series("cached", p.alpha(p.accent2, 0.55), values("mem.cached.bytes", 300, 90)),
            Draw.Series("used", p.accent2, values("mem.used.bytes", 300, 90))
        ), total, s, labels = timeLabels(300), precision = 0, yFormat = { Format.bytes(it) })
    }

    val statsY = area.y + 230f * s + gap
    val statsH = 150f * s
    val statCols = 4
    val statW = (area.w - gap * (statCols - 1)) / statCols
    val stats = listOf(
        Triple("Installed", Format.bytes(total), if (total > 0) "usable to applications" else "—"),
        Triple("Available", Format.bytes(available), "including reclaimable cache"),
        Triple("Swap", if (swapTotal > 0) "${Format.bytes(swapUsed)} / ${Format.bytes(swapTotal)}" else "None", if (swapTotal > 0) "on disk" else "no swap configured"),
        Triple("Pressure", app.snapshot.value("mem.pressure.pct")?.let { Format.percent(it, 1) } ?: "—", "PSI: time stalled on memory")
    )
    for (i in stats.indices) {
        val sb = Box(area.x + i * (statW + gap), statsY, statW, statsH)
        val si = card(g, p, sb, s, stats[i].first, null, listOf(p.accent2, p.accent, p.info, p.warn)[i])
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 24f * s), p.textPrimary, stats[i].second, si.x, si.y + 26f * s)
        Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, stats[i].third, Box(si.x, si.y + 38f * s, si.w, 40f * s), 14f * s, 2)
    }

    val detailY = statsY + statsH + gap
    val detailBox = Box(area.x, detailY, area.w, area.bottom - detailY)
    if (detailBox.h > 80f * s) {
        val inner = card(g, p, detailBox, s, "Largest resident processes", "by RSS", p.accent2)
        processTable(g, p, inner, s, app.processes.sortedByDescending { it.rssBytes }.take(14))
    }
}

// ---------------------------------------------------------------- GPU

internal fun Screens.gpu(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "GPU", "Utilization, memory, clocks and thermals", phone)
    val area = contentStart(box, phone)
    val util = app.snapshot.value("gpu.0.util.pct")
    val vramTotal = app.snapshot.value("gpu.0.mem.total.bytes")
    val vramUsed = app.snapshot.value("gpu.0.mem.used.bytes")
    val available = util != null || vramTotal != null
    if (!available) {
        val b = card(g, p, Box(area.x, area.y, area.w, min(360f * s, area.h)), s, "Graphics", null, p.info)
        emptyState(g, p, b, s, "No GPU telemetry on this device",
            "Pulse found no vendor driver exposing utilization or VRAM.",
            "NVIDIA needs nvidia-smi; AMD and Intel expose counters through /sys/class/drm.")
        val fixed = Box(area.x, area.y + min(360f * s, area.h) + 16f * s, area.w, 120f * s)
        val fi = card(g, p, fixed, s, "What still works", null, p.info)
        Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary,
            "The rest of Pulse is unaffected. Frame-time and per-process GPU memory require elevated access and are intentionally absent rather than estimated.",
            fi, 16f * s, 4)
        return
    }
    if (phone) {
        val utilCard = card(g, p, Box(area.x, area.y, area.w, 190f * s), s, "Utilization", "60 s", p.info)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 24f * s), p.textPrimary,
            util?.let { Format.percent(it, 0) } ?: "—", utilCard.x, utilCard.y + 20f * s)
        Draw.chart(g, p, Box(utilCard.x, utilCard.y + 28f * s, utilCard.w, utilCard.h - 34f * s), listOf(
            Draw.Series("GPU", p.info, values("gpu.0.util.pct", 60, 70))
        ), 100.0, s, labels = timeLabels(60))
        val mem = card(g, p, Box(area.x, area.y + 202f * s, area.w, 132f * s), s, "Memory & thermals", null, p.accent2)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "VRAM", mem.x, mem.y + 8f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 15f * s), p.textPrimary,
            if (vramTotal != null) "${Format.bytes(vramUsed ?: 0.0)} / ${Format.bytes(vramTotal)}" else "not reported",
            mem.x, mem.y + 26f * s)
        Draw.progress(g, p, Box(mem.x, mem.y + 34f * s, mem.w, 6f * s),
            if (vramTotal != null && vramTotal > 0) (vramUsed ?: 0.0) / vramTotal else 0.0, p.accent2)
        val tempV = app.snapshot.value("gpu.0.temp.c")
        val powerV = app.snapshot.value("gpu.0.power.w")
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "TEMPERATURE", mem.x, mem.y + 54f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), if (tempV != null && tempV > 85) p.danger else p.textPrimary,
            tempV?.let { Format.temperature(it) } ?: "—", mem.x, mem.y + 70f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "POWER", mem.x + mem.w * 0.52f, mem.y + 54f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 13f * s), p.textPrimary,
            powerV?.let { Format.watts(it) } ?: "—", mem.x + mem.w * 0.52f, mem.y + 70f * s)
        val engines = card(g, p, Box(area.x, area.y + 346f * s, area.w, 180f * s), s, "Engines", "reported counters", p.accent2)
        val engineRows = listOf(
            "3D" to "gpu.0.engine.3d.pct",
            "Copy" to "gpu.0.engine.copy.pct",
            "Decode" to "gpu.0.engine.decode.pct",
            "Encode" to "gpu.0.engine.encode.pct"
        )
        val erh = engines.h / engineRows.size.coerceAtLeast(1)
        for ((i, row) in engineRows.withIndex()) {
            val top = engines.y + erh * i
            val ev = app.snapshot.value(row.second)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, row.first, engines.x, top + 12f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), if (ev != null) p.textPrimary else p.textTertiary,
                ev?.let { Format.percent(it, 0) } ?: "—", engines.right, top + 12f * s)
            Draw.progress(g, p, Box(engines.x, top + 19f * s, engines.w, 5f * s), (ev ?: 0.0) / 100.0, p.accent2)
        }
        val adapterTop = area.y + 538f * s
        if (adapterTop < area.bottom - 90f * s) {
            val adapter = card(g, p, Box(area.x, adapterTop, area.w, area.bottom - adapterTop), s, "Graphics adapter", null, p.info)
            val specRows = app.spec?.sections?.firstOrNull { it.title == "Graphics" }?.rows
            if (specRows.isNullOrEmpty()) {
                emptyState(g, p, adapter, s, "Adapter not identified", "No driver query was available.")
            } else {
                val rh = adapter.h / specRows.size.coerceAtLeast(1)
                for ((i, row) in specRows.withIndex()) {
                    val top = adapter.y + rh * i
                    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, row.label, adapter.x, top + 13f * s)
                    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary,
                        Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), row.value, adapter.w - 90f * s),
                        adapter.x + 86f * s, top + 13f * s)
                    if (i < specRows.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.4), adapter.x, top + rh - 2f * s, adapter.right, top + rh - 2f * s)
                }
            }
        }
        return
    }
    val gap = 16f * s
    val chartBox = Box(area.x, area.y, area.w * 0.64f, 300f * s)
    val inner = card(g, p, chartBox, s, "Utilization", "60 s", p.info)
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 34f * s), p.textPrimary, util?.let { Format.percent(it, 0) } ?: "—", inner.x, inner.y + 16f * s)
    Draw.chart(g, p, Box(inner.x, inner.y + 26f * s, inner.w, inner.h - 30f * s), listOf(
        Draw.Series("utilization", p.info, values("gpu.0.util.pct", 60, 110))
    ), 100.0, s, labels = timeLabels(60))

    val rightX = area.x + area.w * 0.64f + gap
    val rightW = area.w - area.w * 0.64f - gap
    val vramBox = Box(rightX, area.y, rightW, 146f * s)
    val vInner = card(g, p, vramBox, s, "VRAM", null, p.accent2)
    val frac = if (vramTotal != null && vramTotal > 0) (vramUsed ?: 0.0) / vramTotal else 0.0
    Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 24f * s), p.textPrimary,
        if (vramTotal != null) Format.bytes(vramTotal) else "—", vInner.x, vInner.y + 24f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary,
        if (vramUsed != null) "${Format.bytes(vramUsed)} in use" else "usage not exposed", vInner.x, vInner.y + 42f * s)
    Draw.progress(g, p, Box(vInner.x, vInner.y + 56f * s, vInner.w, 8f * s), frac, p.accent2)

    val gaugeBox = Box(rightX, area.y + 146f * s + gap, rightW, 138f * s)
    val gInner = card(g, p, gaugeBox, s, "Thermals & clocks", null, p.warn)
    val temp = app.snapshot.value("gpu.0.temp.c")
    Draw.gauge(g, p, Box(gInner.x, gInner.y, gInner.w * 0.44f, gInner.h - 6f * s),
        if (temp != null) temp / 100.0 else 0.0, if ((temp ?: 0.0) > 85) p.danger else p.accent2,
        if (temp != null) Format.temperature(temp) else "—", "edge", s)
    val cx = gInner.x + gInner.w * 0.48f
    Draw.statColumn(g, p, Box(cx, gInner.y + 4f * s, gInner.w * 0.52f, 20f * s), s, "Core clock",
        app.snapshot.value("gpu.0.clock.core.mhz")?.let { Format.frequencyMhz(it) } ?: "—")
    Draw.statColumn(g, p, Box(cx, gInner.y + 46f * s, gInner.w * 0.52f, 20f * s), s, "Power",
        app.snapshot.value("gpu.0.power.w")?.let { Format.watts(it) } ?: "—")

    val infoY = area.y + 300f * s + gap
    val infoH = min(240f * s, area.bottom - infoY)
    if (infoH > 150f * s) {
        val specW = area.w * 0.55f
        val iInner = card(g, p, Box(area.x, infoY, specW, infoH), s, "Graphics adapter", null, p.info)
        val spec = app.spec?.sections?.firstOrNull { it.title == "Graphics" }
        if (spec != null) {
            val rh = (iInner.h - 6f * s) / spec.rows.size.coerceAtLeast(1)
            for ((ri, row) in spec.rows.withIndex()) {
                val ry = iInner.y + rh * (ri + 0.55f)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, row.label, iInner.x, ry)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textPrimary,
                    Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), row.value, iInner.w - 100f * s),
                    iInner.x + 94f * s, ry)
                if (ri < spec.rows.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), iInner.x, iInner.y + rh * (ri + 1), iInner.right, iInner.y + rh * (ri + 1))
            }
        } else {
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary, "Adapter identity is unavailable without a driver query.", iInner.x, iInner.y + 14f * s)
        }

        val engBox = Box(area.x + specW + gap, infoY, area.w - specW - gap, infoH)
        val eInner = card(g, p, engBox, s, "Engines & bus", "reported counters", p.accent2)
        val engines = listOf(
            "3D" to "gpu.0.engine.3d.pct",
            "Copy" to "gpu.0.engine.copy.pct",
            "Decode" to "gpu.0.engine.decode.pct",
            "Encode" to "gpu.0.engine.encode.pct"
        )
        val er = (eInner.h - 30f * s) / engines.size.coerceAtLeast(1)
        var ey = eInner.y
        for ((name, key) in engines) {
            val v = app.snapshot.value(key)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary, name, eInner.x, ey + 12f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10.5f * s), if (v != null) p.textPrimary else p.textTertiary,
                if (v != null) Format.percent(v, 0) else "—", eInner.right, ey + 12f * s)
            Draw.progress(g, p, Box(eInner.x, ey + 19f * s, eInner.w, 5f * s), (v ?: 0.0) / 100.0, p.accent2)
            ey += er
        }
        val bus = listOfNotNull(
            app.snapshot.value("gpu.0.clock.mem.mhz")?.let { "Memory clock ${Format.frequencyMhz(it)}" },
            app.snapshot.value("gpu.0.fan.pct")?.let { "Fan ${Format.percent(it, 0)}" },
            app.snapshot.value("gpu.0.pcie.gen")?.let { g -> app.snapshot.value("gpu.0.pcie.width")?.let { "PCIe ${g.roundToInt()} × ${it.roundToInt()}" } }
        ).joinToString("   ")
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textTertiary,
            bus.ifBlank { "Bus and fan counters are not exposed by this driver." }, eInner.x, eInner.bottom - 4f * s)
    }

    val histTop = infoY + infoH + gap
    if (histTop < area.bottom - 80f * s) {
        val hInner = card(g, p, Box(area.x, histTop, area.w, area.bottom - histTop), s, "Engine activity", "60 s · share of time busy", p.info)
        Draw.chart(g, p, Box(hInner.x, hInner.y, hInner.w, hInner.h - 14f * s), listOf(
            Draw.Series("3D", p.accent2, values("gpu.0.engine.3d.pct", 60, 110)),
            Draw.Series("Copy", p.accent3, values("gpu.0.engine.copy.pct", 60, 110)),
            Draw.Series("Decode", p.warn, values("gpu.0.engine.decode.pct", 60, 110)),
            Draw.Series("Encode", p.info, values("gpu.0.engine.encode.pct", 60, 110))
        ), 100.0, s, labels = timeLabels(60))
        var lx = hInner.x
        for ((name, color) in listOf("3D" to p.accent2, "Copy" to p.accent3, "Decode" to p.warn, "Encode" to p.info)) {
            Draw.line(g, color, lx, hInner.bottom + 1f * s, lx + 14f * s, hInner.bottom + 1f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textSecondary, name, lx + 20f * s, hInner.bottom + 5f * s)
            lx += 74f * s
        }
    }
}

// ---------------------------------------------------------------- storage

internal fun Screens.storage(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Storage", "Volumes, throughput and device health", phone)
    val area = contentStart(box, phone)
    val vols = app.snapshot.readings.keys.filter { it.startsWith("vol.") && it.endsWith(".used.pct") }
        .map { it.removePrefix("vol.").removeSuffix(".used.pct") }.sorted()
    val gap = 14f * s
    if (vols.isEmpty()) {
        emptyState(g, p, card(g, p, Box(area.x, area.y, area.w, 200f * s), s, "Volumes"), s, "No volumes reported", "The probe could not enumerate a mounted filesystem.")
        return
    }
    val cols = if (phone) 1 else min(3, vols.size)
    val cw = (area.w - gap * (cols - 1)) / cols
    val ch = if (phone) 92f * s else 104f * s
    for ((i, vol) in vols.withIndex()) {
        val col = i % cols
        val row = i / cols
        val b = Box(area.x + col * (cw + gap), area.y + row * (ch + gap), cw, ch)
        val inner = card(g, p, b, s, vol, null, p.accent3)
        val pct = valueOr("vol.$vol.used.pct", 0.0)
        val usedB = valueOr("vol.$vol.used.bytes", 0.0)
        val freeB = valueOr("vol.$vol.free.bytes", 0.0)
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 22f * s), p.textPrimary, Format.percent(pct, 0), inner.x, inner.y + 20f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary,
            "${Format.bytes(usedB)} used · ${Format.bytes(freeB)} free", inner.x, inner.y + 36f * s)
        Draw.progress(g, p, Box(inner.x, inner.y + 48f * s, inner.w, 6f * s), pct / 100.0, if (pct > 90) p.danger else p.accent3)
    }
    val rows = (vols.size + cols - 1) / cols
    val chartY = area.y + rows * (ch + gap) + 4f * s
    val chartH = area.bottom - chartY
    if (chartH < 80f * s) return
    val readKey = seriesKey("disk.read.rate")
    val writeKey = seriesKey("disk.write.rate")
    val read = readKey?.let { values(it, 60, 90) } ?: FloatArray(90) { Float.NaN }
    val write = writeKey?.let { values(it, 60, 90) } ?: FloatArray(90) { Float.NaN }
    val hasDisk = readKey != null || writeKey != null
    val diskChart = Box(area.x, chartY, if (phone) area.w else area.w * 0.62f, chartH)
    val inner = card(g, p, diskChart, s, "Throughput", "60 s · read and write", p.accent3)
    if (!hasDisk) {
        emptyState(g, p, inner, s, "No disk counters reported", "The probe found no block device with readable statistics.")
    } else {
        Draw.chart(g, p, Box(inner.x, inner.y, inner.w, inner.h - 22f * s), listOf(
            Draw.Series("write", p.accent3, write), Draw.Series("read", p.accent, read)
        ), maxNonNull(read, write), s, labels = timeLabels(60), precision = 0, yFormat = { Format.bytesPerSecond(it) })
        var lx = inner.x
        for ((name, color) in listOf("Read" to p.accent, "Write" to p.accent3)) {
            Draw.line(g, color, lx, inner.bottom - 6f * s, lx + 12f * s, inner.bottom - 6f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, name, lx + 18f * s, inner.bottom - 2f * s)
            lx += 72f * s
        }
        val dR = readKey?.let { valueOr(it) } ?: Double.NaN
        val dW = writeKey?.let { valueOr(it) } ?: Double.NaN
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textTertiary,
            "now  R ${Format.bytesPerSecond(dR)}   W ${Format.bytesPerSecond(dW)}", inner.x + 150f * s, inner.bottom - 2f * s)
    }
    if (phone) return
    val healthBox = Box(area.x + area.w * 0.62f + gap, chartY, area.w - area.w * 0.62f - gap, chartH)
    val hInner = card(g, p, healthBox, s, "Device health", "SMART when readable", p.warn)
    val devices = app.snapshot.readings.keys.filter { it.startsWith("disk.") && it.endsWith(".temp.c") }
        .map { it.removePrefix("disk.").removeSuffix(".temp.c") }.sorted()
    if (devices.isEmpty()) {
        emptyState(g, p, hInner, s, "No device sensor exposed", "Block devices are present but no SMART or temperature node is readable.",
            "nvme-cli or an elevated helper unlocks the full report.")
        return
    }
    val per = (hInner.h - 8f * s) / devices.take(3).size.coerceAtLeast(1)
    for ((di, dev) in devices.take(3).withIndex()) {
        val top = hInner.y + per * di
        val temp = valueOr("disk.$dev.temp.c")
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 12f * s), p.textPrimary, dev, hInner.x, top + 16f * s)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.BOLD, 12f * s), if (temp > 70) p.danger else p.textSecondary,
            Format.temperature(temp), hInner.right, top + 16f * s)
        val stats = listOf(
            "Busy" to app.snapshot.value("disk.$dev.busy.pct")?.let { Format.percent(it, 1) },
            "Queue" to app.snapshot.value("disk.$dev.queue.depth")?.let { Format.number(it, 2) },
            "Latency" to app.snapshot.value("disk.$dev.latency.ms")?.let { Format.number(it, 2) + " ms" },
            "SMART" to app.snapshot.value("disk.$dev.smart.health")?.let { if (it < 0.5) "healthy" else "attention" },
            "Power-on" to app.snapshot.value("disk.$dev.smart.poh")?.let { Format.duration(it * 3600) },
            "Wear" to app.snapshot.value("disk.$dev.smart.wear.pct")?.let { Format.percent(it, 0) }
        )
        val rh = (per - 26f * s) / stats.size.coerceAtLeast(1)
        for ((si, stat) in stats.withIndex()) {
            val sy = top + 26f * s + rh * si + 10f * s
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary, stat.first, hInner.x, sy)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary, stat.second ?: "—", hInner.right, sy)
        }
        if (di < devices.take(3).size - 1) Draw.line(g, p.glassBorder, hInner.x, top + per - 4f * s, hInner.right, top + per - 4f * s)
    }
}

// ---------------------------------------------------------------- network

internal fun Screens.network(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Network", "Throughput, interfaces and link quality", phone)
    val area = contentStart(box, phone)
    val ifaces = app.snapshot.readings.keys.filter { it.startsWith("net.") && it.endsWith(".rx.rate") }
        .map { it.removePrefix("net.").removeSuffix(".rx.rate") }.filter { it != "total" }.sorted()
    val rx = netRate("rx")
    val tx = netRate("tx")
    val hasTraffic = rx.isFinite() && tx.isFinite()
    if (phone) {
        val c = card(g, p, Box(area.x, area.y, area.w, 210f * s), s, "Throughput", "60 s · receive and transmit", p.accent3)
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 22f * s), p.textPrimary,
            if (hasTraffic) "↓ ${Format.bitsPerSecond(rx)}  ↑ ${Format.bitsPerSecond(tx)}" else "No interface reported",
            c.x, c.y + 18f * s)
        Draw.chart(g, p, Box(c.x, c.y + 26f * s, c.w, c.h - 32f * s), listOf(
            Draw.Series("rx", p.accent3, values("net.rx.rate", 60, 70)),
            Draw.Series("tx", p.accent2, values("net.tx.rate", 60, 70))
        ), maxNonNull(values("net.rx.rate", 60, 70), values("net.tx.rate", 60, 70)), s, labels = timeLabels(60), yFormat = { Format.bitsPerSecond(it) })
        val listTop = area.y + 222f * s
        val listH = 226f * s
        val list = card(g, p, Box(area.x, listTop, area.w, listH), s, "Interfaces", "${ifaces.size} active", p.accent3)
        if (ifaces.isEmpty()) {
            emptyState(g, p, list, s, "No interfaces reported", "The probe found no physical network device.")
        } else {
            val rh = list.h / ifaces.size.coerceAtLeast(1)
            for ((ri, i) in ifaces.withIndex()) {
                val top = list.y + rh * ri
                Draw.dot(g, p.accent3, list.x + 2f * s, top + 14f * s, 2.5f * s)
                Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 11f * s), p.textPrimary, i, list.x + 12f * s, top + 17f * s)
                Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textSecondary,
                    "↓ ${Format.bitsPerSecond(valueOr("net.$i.rx.rate"))}   ↑ ${Format.bitsPerSecond(valueOr("net.$i.tx.rate"))}",
                    list.right, top + 17f * s)
                Draw.progress(g, p, Box(list.x + 12f * s, top + 28f * s, list.w - 12f * s, 5f * s),
                    (valueOr("net.$i.util.pct", 0.0) / 100.0), p.accent3)
                if (ri < ifaces.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), list.x, top + rh - 2f * s, list.right, top + rh - 2f * s)
            }
        }
        val errTop = listTop + listH + 12f * s
        if (errTop < area.bottom - 100f * s) {
            val eInner = card(g, p, Box(area.x, errTop, area.w, area.bottom - errTop), s, "Errors & drops", "per second", p.warn)
            fun sumOf(suffix: String): Double {
                val keys = app.snapshot.readings.keys.filter { it.startsWith("net.") && it.endsWith(".$suffix") && !it.startsWith("net.total.") }
                val reported = keys.mapNotNull { app.snapshot.value(it) }
                return if (reported.isEmpty()) Double.NaN else reported.sum()
            }
            val errStats = listOf(
                Triple("Receive errors", sumOf("rx.errors"), "check cable / driver"),
                Triple("Receive drops", sumOf("rx.dropped"), "buffer pressure"),
                Triple("Transmit errors", sumOf("tx.errors"), "driver reported"),
                Triple("Transmit drops", sumOf("tx.dropped"), "queue overflow")
            )
            val cols = 2
            val tileGap = 8f * s
            val tw = (eInner.w - tileGap) / cols
            val th = (eInner.h - 14f * s - tileGap) / 2f
            for ((i, row) in errStats.withIndex()) {
                val col = i % cols
                val r = i / cols
                val top = eInner.y + r * (th + tileGap)
                val tx = eInner.x + col * (tw + tileGap)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary, row.first.uppercase(), tx, top + 11f * s)
                Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 14f * s), if (row.second.isFinite() && row.second > 0) p.warn else p.textPrimary,
                    if (row.second.isFinite()) "${Format.number(row.second, 1)}/s" else "—", tx, top + 29f * s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textSecondary,
                    Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), row.third, tw), tx, top + 42f * s)
            }
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f * s), p.textTertiary,
                "Kernel counters only; a reset is read as a reset, never a negative spike.", eInner.x, eInner.bottom - 2f * s)
        }
        return
    }
    val gap = 16f * s
    val topH = 240f * s
    val chartBox = Box(area.x, area.y, area.w * 0.64f, topH)
    val inner = card(g, p, chartBox, s, "Throughput", "60 s · receive and transmit", p.accent3)
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 28f * s), p.textPrimary,
        if (hasTraffic) "↓ ${Format.bitsPerSecond(rx)}   ↑ ${Format.bitsPerSecond(tx)}" else "No interface reported — rates unavailable",
        inner.x, inner.y + 18f * s)
    Draw.chart(g, p, Box(inner.x, inner.y + 24f * s, inner.w, inner.h - 28f * s), listOf(
        Draw.Series("rx", p.accent3, values("net.rx.rate", 60, 110)),
        Draw.Series("tx", p.accent2, values("net.tx.rate", 60, 110))
    ), maxNonNull(values("net.rx.rate", 60, 110), values("net.tx.rate", 60, 110)), s, labels = timeLabels(60), yFormat = { Format.bitsPerSecond(it) })

    val statX = area.x + area.w * 0.64f + gap
    val statW = area.w - area.w * 0.64f - gap
    val statBox = Box(statX, area.y, statW, topH)
    val sInner = card(g, p, statBox, s, "Link", null, p.accent3)
    val rssi = app.snapshot.value("net.wifi.rssi.dbm")
    val conns = app.snapshot.value("net.connections.count")
    val speed = app.snapshot.readings.entries.firstOrNull { it.key.startsWith("net.") && it.key.endsWith(".link.speed") }?.value?.value
    Draw.statColumn(g, p, Box(sInner.x, sInner.y + 4f * s, sInner.w, 22f * s), s, "Link speed", speed?.let { Format.bitsPerSecond(it) } ?: "—")
    Draw.statColumn(g, p, Box(sInner.x, sInner.y + 54f * s, sInner.w, 22f * s), s, "Wi-Fi signal", rssi?.let { "${it.roundToInt()} dBm" } ?: "not wireless")
    Draw.statColumn(g, p, Box(sInner.x, sInner.y + 104f * s, sInner.w, 22f * s), s, "Open sockets", conns?.let { Format.count(it) } ?: "—")

    val ifY = area.y + topH + gap
    val midH = 250f * s
    val ifBox = Box(area.x, ifY, area.w * 0.60f, midH)
    val ifInner = card(g, p, ifBox, s, "Interfaces", "${ifaces.size} active", p.accent3)
    if (ifaces.isEmpty()) {
        emptyState(g, p, ifInner, s, "No interfaces reported", "The probe found no physical network device.")
    } else {
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s), p.textTertiary, "INTERFACE", ifInner.x, ifInner.y + 6f * s)
        Draw.textRight(g, Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s), p.textTertiary, "RECEIVE", ifInner.x + ifInner.w * 0.60f, ifInner.y + 6f * s)
        Draw.textRight(g, Fonts.derive(Fonts.display, Font.BOLD, 9.5f * s), p.textTertiary, "TRANSMIT", ifInner.right, ifInner.y + 6f * s)
        val rh = (ifInner.h - 20f * s) / ifaces.size.coerceAtLeast(1)
        for ((ri, i) in ifaces.withIndex()) {
            val top = ifInner.y + 20f * s + rh * ri
            Draw.dot(g, p.accent3, ifInner.x + 2f * s, top + 14f * s, 2.5f * s)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 11f * s), p.textPrimary, i, ifInner.x + 12f * s, top + 17f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10.5f * s), p.textSecondary, Format.bitsPerSecond(valueOr("net.$i.rx.rate")), ifInner.x + ifInner.w * 0.60f, top + 17f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10.5f * s), p.textSecondary, Format.bitsPerSecond(valueOr("net.$i.tx.rate")), ifInner.right, top + 17f * s)
            Draw.progress(g, p, Box(ifInner.x + 12f * s, top + 25f * s, ifInner.w - 12f * s, 3f * s),
                valueOr("net.$i.util.pct", 0.0) / 100.0, p.accent3)
        }
    }

    val errBox = Box(area.x + area.w * 0.60f + gap, ifY, area.w - area.w * 0.60f - gap, midH)
    val eInner = card(g, p, errBox, s, "Errors & drops", "per second", p.warn)
    fun sumOf(suffix: String): Double {
        val keys = app.snapshot.readings.keys.filter { it.startsWith("net.") && it.endsWith(".$suffix") && !it.startsWith("net.total.") }
        val reported = keys.mapNotNull { app.snapshot.value(it) }
        return if (reported.isEmpty()) Double.NaN else reported.sum()
    }
    val errStats = listOf(
        "Receive errors" to (sumOf("rx.errors") to (if (sumOf("rx.errors") > 0) "check cable / driver" else "clean")),
        "Receive drops" to (sumOf("rx.dropped") to (if (sumOf("rx.dropped") > 0) "buffer pressure" else "none")),
        "Transmit errors" to (sumOf("tx.errors") to "driver reported"),
        "Transmit drops" to (sumOf("tx.dropped") to "queue overflow")
    )
    val erh = eInner.h / errStats.size.coerceAtLeast(1)
    for ((i, row) in errStats.withIndex()) {
        val v = row.second.first
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, row.first.uppercase(), eInner.x, eInner.y + erh * i + 12f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 15f * s), if (v.isFinite() && v > 0) p.warn else p.textPrimary,
            if (v.isFinite()) "${Format.number(v, 1)}/s" else "—", eInner.x, eInner.y + erh * i + 30f * s)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary, row.second.second, eInner.x, eInner.y + erh * i + 44f * s)
    }

    val trafficY = ifY + midH + gap
    val trafficBox = Box(area.x, trafficY, area.w, area.bottom - trafficY)
    if (trafficBox.h > 90f * s) {
        val tInner = card(g, p, trafficBox, s, "Traffic by interface", "receive and transmit, 60 s", p.accent3)
        val maxRate = ifaces.maxOfOrNull { maxOf(valueOr("net.$it.rx.rate", 0.0), valueOr("net.$it.tx.rate", 0.0)) } ?: 1.0
        val rh = tInner.h / ifaces.size.coerceAtLeast(1)
        for ((ri, i) in ifaces.withIndex()) {
            val top = tInner.y + rh * ri
            val rxI = valueOr("net.$i.rx.rate", 0.0)
            val txI = valueOr("net.$i.tx.rate", 0.0)
            Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 10.5f * s), p.textPrimary, i, tInner.x, top + 14f * s)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textSecondary,
                "↓ ${Format.bitsPerSecond(rxI)}   ↑ ${Format.bitsPerSecond(txI)}", tInner.right, top + 14f * s)
            val bw = tInner.w * 0.62f
            Draw.progress(g, p, Box(tInner.x, top + 22f * s, bw, 5f * s), rxI / maxRate.coerceAtLeast(1.0), p.accent3)
            Draw.progress(g, p, Box(tInner.x, top + 31f * s, bw, 5f * s), txI / maxRate.coerceAtLeast(1.0), p.accent2)
        }
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textTertiary,
            "Rates are computed from monotonic kernel counters. A reset counter is read as a reset, never as a negative spike.",
            tInner.x, tInner.bottom - 2f * s)
    }
}

// ---------------------------------------------------------------- processes

internal fun Screens.processes(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Processes", "${app.processes.size} shown · ${app.snapshot.value("sys.thread.count")?.let { Format.count(it) } ?: "—"} threads total", phone)
    val area = contentStart(box, phone)
    val filterBox = Box(area.x, area.y, if (phone) area.w else 280f * s, 30f * s)
    Draw.well(g, p, filterBox)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary,
        if (app.processFilter.isBlank()) "Filter by name, pid or user" else app.processFilter,
        filterBox.x + 10f * s, filterBox.y + 19f * s)
    if (!phone) {
        var x = filterBox.right + 12f * s
        for (sort in ProcessSort.entries) {
            val w = (Fonts.width(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), sort.label) + 20f * s)
            val b = Box(x, area.y + 3f * s, w, 24f * s)
            val active = app.processSort == sort
            Draw.chip(g, p, b, sort.label, if (active) p.accent else p.textSecondary, s)
            hit(b, "Sort by ${sort.label}") {
                if (app.processSort == sort) app.processSortDesc = !app.processSortDesc else { app.processSort = sort; app.processSortDesc = true }
            }
            x += w + 6f * s
        }
    }
    val tableY = area.y + 40f * s
    val tableBox = Box(area.x, tableY, area.w, area.bottom - tableY)
    val inner = if (phone) tableBox else {
        val t = card(g, p, Box(tableBox.x, tableBox.y, tableBox.w * 0.72f, tableBox.h), s, "All processes", "click a row for details", p.accent)
        t
    }
    if (app.processes.isEmpty()) {
        emptyState(g, p, inner, s, "No processes match", "Adjust the filter or widen the sample.", "Process enumeration needs permission on some systems.")
    } else {
        processTable(g, p, inner, s, app.processes.take(60))
    }
    if (!phone) {
        val detail = Box(tableBox.x + tableBox.w * 0.72f + 16f * s, tableBox.y, tableBox.w * 0.28f - 16f * s, tableBox.h)
        val dInner = card(g, p, detail, s, "Selection", null, p.accent2)
        val sel = app.selectedProcess
        if (sel == null) {
            Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary,
                "Select a process to see its executable, memory, I/O and the actions Pulse can safely take.",
                dInner, 17f * s, 5)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary,
                "Ending a process asks for confirmation.", dInner.x, dInner.bottom - 8f * s)
        } else {
            processSummary(g, p, dInner, s, sel)
        }
    }
}

private fun Screens.processSummary(g: Graphics2D, p: Palette, box: Box, s: Float, proc: ProcessSample) {
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 16f * s), p.textPrimary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.BOLD, 16f * s), proc.displayName, box.w), box.x, box.y + 18f * s)
    Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textTertiary, "pid ${proc.pid} · ${proc.user ?: "unknown user"}", box.x, box.y + 34f * s)
    Draw.chip(g, p, Box(box.x, box.y + 46f * s, 62f * s, 18f * s), proc.state.name, stateColor(p, proc), s)
    var y = box.y + 82f * s
    val rows = listOf(
        "CPU" to Format.percent(proc.cpuPct, 1),
        "Memory" to Format.bytes(proc.rssBytes.toDouble()),
        "Virtual" to Format.bytes(proc.virtualBytes.toDouble()),
        "Threads" to proc.threads.toString(),
        "Read" to Format.bytesPerSecond(proc.readBytesPerSec),
        "Write" to Format.bytesPerSecond(proc.writeBytesPerSec)
    )
    for (row in rows) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, row.first, box.x, y)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textPrimary, row.second, box.right, y)
        y += 19f * s
    }
    Draw.line(g, p.glassBorder, box.x, y + 2f * s, box.right, y + 2f * s)
    val btnY = y + 14f * s
    val bw = (box.w - 8f * s) / 2
    for ((i, a) in listOf(ProcessAction.SUSPEND, ProcessAction.END, ProcessAction.PRIORITY_LOW, ProcessAction.RESUME).withIndex()) {
        val b = Box(box.x + (i % 2) * (bw + 8f * s), btnY + (i / 2) * (28f * s + 6f * s), bw, 26f * s)
        Draw.button(g, p, b, a.label, s, primary = a == ProcessAction.RESUME, danger = a == ProcessAction.END)
        hit(b, a.label) { app.runProcessAction(a, proc) }
    }
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "Actions are logged with pid and start time.", box.x, box.bottom - 4f * s)
}

internal fun Screens.processDetail(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    val proc = app.selectedProcess
    val title = proc?.displayName ?: "Process"
    val subtitle = proc?.let { "pid ${it.pid} · started ${java.time.Instant.ofEpochMilli(it.startTimeMs).atZone(java.time.ZoneId.systemDefault()).toLocalTime()}" } ?: "No process selected"
    if (phone) {
        val tf = Fonts.derive(Fonts.display, Font.BOLD, 26f * s)
        val sf = Fonts.derive(Fonts.display, Font.PLAIN, 12f * s)
        Draw.text(g, tf, p.textPrimary, Draw.truncate(g, tf, title, box.w - 120f * s), box.x + 16f, box.y + 30f * s)
        Draw.text(g, sf, p.textSecondary, Draw.truncate(g, sf, subtitle, box.w - 32f * s), box.x + 16f, box.y + 50f * s)
    } else {
        page(g, p, box, s, title, subtitle, false)
    }
    val area = contentStart(box, phone)
    val back = if (phone) Box(box.right - 16f * s - 62f * s, box.y + 8f * s, 62f * s, 24f * s)
    else Box(box.right - 26f * s - 60f * s, box.y + 48f * s, 60f * s, 22f * s)
    Draw.button(g, p, back, "Back", s)
    hit(back, "Back to processes") { app.back() }
    if (proc == null) {
        emptyState(g, p, area, s, "Nothing selected", "Open Processes and choose a row.")
        return
    }
    val gap = 16f * s
    val headerH = 92f * s
    val hBox = card(g, p, Box(area.x, area.y, area.w, headerH), s, null, null, stateColor(p, proc))
    val pidLabel = "pid ${proc.pid}"
    val pidFont = Fonts.derive(Fonts.mono, Font.BOLD, 26f * s)
    Draw.text(g, pidFont, p.textPrimary, pidLabel, hBox.x, hBox.y + 20f * s)
    val chipX = hBox.x + Fonts.width(g, pidFont, pidLabel) + 12f * s
    Draw.chip(g, p, Box(chipX, hBox.y + 4f * s, 74f * s, 19f * s), proc.state.name, stateColor(p, proc), s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f * s), p.textSecondary, proc.exePath ?: proc.cmdline ?: "Path not available", hBox.x, hBox.y + 42f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textTertiary, "${proc.user ?: "unknown user"} · ${proc.threads} threads · ppid ${proc.ppid}", hBox.x, hBox.y + 60f * s)
    val chartY = area.y + headerH + gap
    val chartBox = Box(area.x, chartY, if (phone) area.w else area.w * 0.62f, min(200f * s, area.bottom - chartY - 10f * s))
    val cInner = card(g, p, chartBox, s, "CPU share of one core", "60 s", p.accent)
    val h = app.processHistory(proc, 90)
    Draw.chart(g, p, Box(cInner.x, cInner.y, cInner.w, cInner.h - 6f * s), listOf(Draw.Series("cpu", p.accent, h)), max(10.0, maxNonNull(h)), s, labels = timeLabels(60))
    val rows = listOf(
        "Memory (RSS)" to Format.bytes(proc.rssBytes.toDouble()),
        "Virtual memory" to Format.bytes(proc.virtualBytes.toDouble()),
        "Disk read" to Format.bytesPerSecond(proc.readBytesPerSec),
        "Disk write" to Format.bytesPerSecond(proc.writeBytesPerSec),
        "GPU memory" to (proc.gpuMemBytes?.let { Format.bytes(it.toDouble()) } ?: "not exposed"),
        "Network" to (proc.netBytesPerSec?.let { Format.bitsPerSecond(it) } ?: "not exposed")
    )
    val actions = listOf(ProcessAction.SUSPEND, ProcessAction.RESUME, ProcessAction.PRIORITY_LOW, ProcessAction.PRIORITY_NORMAL, ProcessAction.END)
    if (phone) {
        val statsTop = chartY + chartBox.h + 12f * s
        val statsH = 190f * s
        val stInner = card(g, p, Box(area.x, statsTop, area.w, statsH), s, "Resource use", null, p.accent2)
        val rh = stInner.h / rows.size.coerceAtLeast(1)
        for ((i, row) in rows.withIndex()) {
            val top = stInner.y + rh * i
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, row.first, stInner.x, top + rh * 0.6f)
            Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textPrimary, row.second, stInner.right, top + rh * 0.6f)
            if (i < rows.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.4), stInner.x, top + rh - 2f * s, stInner.right, top + rh - 2f * s)
        }
        val actTop = statsTop + statsH + 12f * s
        if (actTop < area.bottom - 90f * s) {
            val aInner = card(g, p, Box(area.x, actTop, area.w, area.bottom - actTop), s, "Actions", "always logged", p.warn)
            var ax = aInner.x
            var ay = aInner.y + 4f * s
            for (a in actions) {
                val w = (Fonts.width(g, Fonts.derive(Fonts.display, Font.BOLD, 10.5f * s), a.label) + 24f * s)
                if (ax + w > aInner.right && ax > aInner.x) {
                    ax = aInner.x
                    ay += 38f * s
                }
                val b = Box(ax, ay, w, 30f * s)
                Draw.button(g, p, b, a.label, s, danger = a == ProcessAction.END, primary = a == ProcessAction.RESUME)
                hit(b, a.label) { app.runProcessAction(a, proc) }
                ax += w + 8f * s
            }
            val cmd = proc.cmdline
            if (cmd != null) {
                Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), p.textTertiary,
                    Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f * s), cmd, aInner.w),
                    aInner.x, aInner.bottom - 2f * s)
            }
        }
        return
    }
    val rightX = area.x + area.w * 0.62f + gap
    val rightW = area.w - area.w * 0.62f - gap
    val stats = Box(rightX, chartY, rightW, chartBox.h)
    val stInner = card(g, p, stats, s, "Resource use", null, p.accent2)
    var y = stInner.y + 8f * s
    for ((label, value) in rows) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textSecondary, label, stInner.x, y)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10.5f * s), p.textPrimary, value, stInner.right, y)
        y += 22f * s
    }
    val actY = chartY + chartBox.h + gap
    if (actY < area.bottom - 60f * s) {
        val actH = 142f * s
        val actBox = Box(area.x, actY, area.w, min(actH, area.bottom - actY))
        val aInner = card(g, p, actBox, s, "Actions", "always logged, never escalated silently", p.warn)
        var x = aInner.x
        for (a in actions) {
            val w = (Fonts.width(g, Fonts.derive(Fonts.display, Font.BOLD, 11f * s), a.label) + 28f * s)
            val b = Box(x, aInner.y + 8f * s, w, 30f * s)
            Draw.button(g, p, b, a.label, s, danger = a == ProcessAction.END, primary = a == ProcessAction.RESUME)
            hit(b, a.label) { app.runProcessAction(a, proc) }
            x += w + 8f * s
        }
        val cmd = proc.cmdline
        if (cmd != null) {
            Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), p.textTertiary,
                Draw.truncate(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9.5f * s), cmd, aInner.w), aInner.x, aInner.y + 52f * s)
        }
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
            "Identity is pid + start time. Pulse refuses pid 1, itself, and any action the OS denies; every attempt is appended to the action log.",
            aInner.x, aInner.y + 70f * s)

        val explainTop = actY + actBox.h + gap
        if (explainTop < area.bottom - 90f * s) {
            val eInner = card(g, p, Box(area.x, explainTop, area.w, area.bottom - explainTop), s, "What each action does", "privilege is never escalated silently", p.info)
            val explain = listOf(
                Triple("Suspend", "Sends SIGSTOP. The process keeps its memory but receives no CPU until resumed.", "T0 · same user"),
                Triple("Resume", "Sends SIGCONT. Safe on a process Pulse did not stop.", "T0 · same user"),
                Triple("Lower priority", "Renices to +10. Affects scheduling only, never memory or I/O limits.", "T0 · same user"),
                Triple("Normal priority", "Returns the nice value to 0. A process started at a lower priority keeps its own value.", "T0 · same user"),
                Triple("End process", "Sends SIGTERM first, then reports the result. Pulse does not send SIGKILL automatically.", "T0 · pid ≠ 1, ≠ Pulse")
            )
            val rh = eInner.h / explain.size.coerceAtLeast(1)
            for ((i, line) in explain.withIndex()) {
                val top = eInner.y + rh * i
                Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10.5f * s), p.textPrimary, line.first, eInner.x, top + 13f * s)
                Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f * s), p.textTertiary, line.third, eInner.right, top + 13f * s)
                Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary,
                    Draw.truncate(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), line.second, eInner.w - 150f * s),
                    eInner.x, top + 27f * s)
                if (i < explain.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.4), eInner.x, top + rh - 2f * s, eInner.right, top + rh - 2f * s)
            }
        }
    }
}
