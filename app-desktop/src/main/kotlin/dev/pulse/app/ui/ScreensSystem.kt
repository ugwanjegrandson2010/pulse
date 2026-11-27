package dev.pulse.app.ui

import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import dev.pulse.core.model.Format
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.min

/**
 * S15: the menu-bar / notification-area presence and the always-on-top HUD. The screen shows the
 * real shape of both surfaces; it is also the honest note that neither exists in a headless
 * session, where the app is verified through painted frames instead of a desktop shell.
 */
internal fun Screens.trayAndHud(g: Graphics2D, p: Palette, box: Box, s0: Float, phone: Boolean) {
    val s = scaleOf(box, phone)
    page(g, p, box, s, "Menu bar & HUD", "A two-line presence, not a second application", phone)
    val area = contentStart(box, phone)
    val gap = 16f * s
    val colW = if (phone) area.w else (area.w - gap) / 2

    val tray = card(g, p, Box(area.x, area.y, colW, if (phone) 250f * s else 300f * s), s, "Menu bar menu", "one dropdown", p.accent)
    // A faithful mock of the real popup: monochrome glyph row, two readings, four actions.
    val menuW = min(280f * s, tray.w)
    val menu = Box(tray.x, tray.y + 4f * s, menuW, min(230f * s, tray.h - 8f * s))
    Draw.glass(g, p, menu, 10f, strong = true)
    var y = menu.y + 10f * s
    val cpu = app.snapshot.value("cpu.total.pct") ?: Double.NaN
    val memUsed = app.snapshot.value("mem.used.bytes") ?: Double.NaN
    val memTotal = app.snapshot.value("mem.total.bytes") ?: Double.NaN
    val netRx = netRate("rx")
    val netTx = netRate("tx")
    val netValid = netRx.isFinite() && netTx.isFinite()
    val net = if (netValid) netRx + netTx else Double.NaN
    Draw.dot(g, if (app.paused) p.warn else p.ok, menu.x + 14f * s, y + 6f * s, 3f * s)
    Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 11f * s), p.textPrimary, "Pulse · ${app.snapshot.hostname.ifBlank { "this device" }}", menu.x + 24f * s, y + 10f * s)
    y += 26f * s
    val rows = listOf("CPU" to Format.percent(cpu, 0), "Memory" to "${Format.bytes(memUsed)} / ${Format.bytes(memTotal)}", "Network" to if (netValid) Format.bitsPerSecond(net) else "not reported")
    for ((label, value) in rows) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, label, menu.x + 14f * s, y + 8f * s)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 10f * s), p.textPrimary, value, menu.right - 14f * s, y + 8f * s)
        y += 22f * s
    }
    Draw.line(g, p.glassBorder, menu.x + 10f * s, y, menu.right - 10f * s, y)
    y += 8f * s
    for (action in listOf("Open Pulse", "Pause sampling", "Copy snapshot", "Quit")) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), if (action == "Quit") p.danger else p.textPrimary, action, menu.x + 14f * s, y + 8f * s)
        y += 21f * s
    }
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, "The menu never starts a sampling loop of its own.", tray.x, tray.bottom - 4f * s)

    val hudBox = Box(area.x + (if (phone) 0f else colW + gap), area.y + (if (phone) 264f * s else 0f), colW, if (phone) 190f * s else 300f * s)
    val hud = card(g, p, hudBox, s, "HUD", "always on top, 44 px", p.info)
    val strip = Box(hud.x, hud.y + 6f * s, min(330f * s, hud.w), 52f * s)
    Draw.glass(g, p, strip, 12f, strong = true, accentHair = p.accent)
    var x = strip.x + 12f * s
    Draw.dot(g, p.accent, x, strip.cy, 3.5f * s)
    x += 12f * s
    for ((label, value, color) in listOf(
        Triple("CPU", Format.percent(cpu, 0), p.accent),
        Triple("MEM", Format.percent(memUsed / memTotal * 100, 0), p.accent2),
        Triple("NET", Format.bitsPerSecond(net), p.accent3)
    )) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 7.5f * s), p.textTertiary, label, x, strip.y + 18f * s)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 11f * s), color, value, x, strip.y + 34f * s)
        x += 66f * s
    }
    Draw.sparkline(g, p, Box(x, strip.y + 12f * s, (strip.right - x - 10f * s).coerceAtLeast(20f), 28f * s), values("cpu.total.pct", 60, 40), p.accent, s, 100.0, fill = false)
    Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary,
        "Click to open · drag to move · right-click to hide", hud.x, strip.bottom + 14f * s)
    var sy = strip.bottom + 30f * s
    for ((label, on) in listOf("Show HUD" to app.showHud, "Start Pulse at login" to true, "Keep above other windows" to true)) {
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f * s), p.textSecondary, label, hud.x, sy + 8f * s)
        Draw.toggle(g, p, Box(hud.right - 36f * s, sy, 30f * s, 16f * s), on)
        sy += 26f * s
    }

    fun platformCard(b: Box, stacked: Boolean) {
        val ci = card(g, p, b, s, "Platform behaviour", "one implementation per shell", p.ok)
        val data = if (stacked) listOf(
            "Linux" to "StatusNotifierItem with a HUD fallback.",
            "Windows" to "Notification area; no background service.",
            "macOS" to "Menu bar extra; Dock icon optional."
        ) else listOf(
            "Linux" to "StatusNotifierItem through the desktop's AppIndicator host; falls back to a legacy tray if present, otherwise the HUD alone.",
            "Windows" to "Notification area with a native popup menu. No background service is installed.",
            "macOS" to "Menu bar extra. The Dock icon can be hidden in Settings; Pulse keeps running as an accessory app."
        )
        if (stacked) {
            val rh = ci.h / data.size.coerceAtLeast(1)
            for ((i, item) in data.withIndex()) {
                val top = ci.y + rh * i
                Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10.5f * s), p.textPrimary, item.first, ci.x, top + 14f * s)
                Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary, item.second,
                    Box(ci.x, top + 20f * s, ci.w, rh - 22f * s), 13f * s, 4)
                if (i < data.size - 1) Draw.line(g, p.alpha(p.glassBorder, 0.5), ci.x, top + rh - 2f * s, ci.right, top + rh - 2f * s)
            }
        } else {
            val cw = ci.w / data.size
            var cx = ci.x
            for (item in data) {
                Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 10.5f * s), p.textPrimary, item.first, cx, ci.y + 10f * s)
                Draw.wrap(g, Fonts.derive(Fonts.display, Font.PLAIN, 9.5f * s), p.textSecondary, item.second,
                    Box(cx, ci.y + 18f * s, cw - 22f * s, ci.h - 22f * s), 13f * s, 6)
                cx += cw
            }
        }
    }

    if (phone) {
        val top = area.y + 466f * s
        if (top < area.bottom - 120f * s) platformCard(Box(area.x, top, area.w, area.bottom - top), stacked = true)
    } else {
        platformCard(Box(area.x, area.y + 316f * s, area.w, 140f * s), stacked = false)
        val keys = listOf(
            "Ctrl + K" to ("Command palette" to "search every screen and action"),
            "Ctrl + P" to ("Command palette" to "same palette, second binding"),
            "Space" to ("Pause sampling" to "freeze every graph without losing history"),
            "T" to ("Switch theme" to "dark and light are separate token sets"),
            "Esc" to ("Close" to "palette, menu or overlay"),
            "←" to ("Back" to "return to the previous screen"),
            "1 … 5" to ("Jump" to "Overview, CPU, Memory, Network, Processes"),
            "Tray click" to ("Open menu" to "two readings and four actions")
        )
        val keyTop = area.y + 472f * s
        val kInner = card(g, p, Box(area.x, keyTop, area.w, area.bottom - keyTop), s, "Pointer & keys", "global window bindings", p.accent)
        val cols = 2
        val rows = (keys.size + cols - 1) / cols
        val cw = kInner.w / cols
        val rh = kInner.h / rows.coerceAtLeast(1)
        for ((i, item) in keys.withIndex()) {
            val col = i / rows
            val row = i % rows
            val x = kInner.x + col * cw
            val top = kInner.y + row * rh
            Draw.text(g, Fonts.derive(Fonts.mono, Font.BOLD, 10f * s), p.accent, item.first, x, top + rh * 0.42f)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f * s), p.textPrimary, item.second.first, x + 92f * s, top + rh * 0.42f)
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f * s), p.textTertiary, item.second.second, x + 92f * s, top + rh * 0.42f + 14f * s)
        }
    }
}
