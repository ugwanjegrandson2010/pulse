package dev.pulse.app.ui

import dev.pulse.app.AppState
import dev.pulse.app.Screen
import dev.pulse.app.ToastKind
import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palette
import dev.pulse.core.demo.ScenarioLibrary
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.event.KeyEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The application frame: rail, top bar, content, status bar, phone tab bar and the command
 * palette. All geometry is computed from the size it is handed, so the same paint code produces
 * the 1440x900 desktop window and the 390x844 phone preview.
 */
class Shell(val app: AppState) {

    val screens = Screens(app)
    val regions = ArrayList<Region>(128)

    @Volatile var phoneMenu: Boolean = false
    @Volatile var hovered: Region? = null

    private data class NavItem(val screen: Screen, val glyph: Glyph)
    private enum class Glyph { OVERVIEW, CPU, MEMORY, GPU, STORAGE, NETWORK, PROCESSES, SPECS, HISTORY, INSIGHTS, ALERTS, DATA, SETTINGS, DIAGNOSTICS, HUD }

    private val groups = listOf(
        "MONITOR" to listOf(
            NavItem(Screen.OVERVIEW, Glyph.OVERVIEW),
            NavItem(Screen.CPU, Glyph.CPU),
            NavItem(Screen.MEMORY, Glyph.MEMORY),
            NavItem(Screen.GPU, Glyph.GPU),
            NavItem(Screen.STORAGE, Glyph.STORAGE),
            NavItem(Screen.NETWORK, Glyph.NETWORK),
            NavItem(Screen.PROCESSES, Glyph.PROCESSES)
        ),
        "UNDERSTAND" to listOf(
            NavItem(Screen.SPECS, Glyph.SPECS),
            NavItem(Screen.HISTORY, Glyph.HISTORY),
            NavItem(Screen.INSIGHTS, Glyph.INSIGHTS),
            NavItem(Screen.ALERTS, Glyph.ALERTS)
        ),
        "SYSTEM" to listOf(
            NavItem(Screen.DATA, Glyph.DATA),
            NavItem(Screen.SETTINGS, Glyph.SETTINGS),
            NavItem(Screen.DIAGNOSTICS, Glyph.DIAGNOSTICS),
            NavItem(Screen.TRAY, Glyph.HUD)
        )
    )

    // ------------------------------------------------------------------ frame

    fun paint(g: Graphics2D, width: Float, height: Float) {
        regions.clear()
        val p = app.palette
        val phone = width < 720f
        Draw.background(g, p, Box(0f, 0f, width, height))
        Fonts.hints(g)
        if (app.screen == Screen.ONBOARDING) {
            screens.paint(g, p, Box(0f, 0f, width, height), 1f, phone)
            regions += screens.regions
            paletteOverlay(g, p, width, height)
            return
        }
        if (phone) phoneFrame(g, p, width, height) else desktopFrame(g, p, width, height)
        paletteOverlay(g, p, width, height)
    }

    private fun desktopFrame(g: Graphics2D, p: Palette, width: Float, height: Float) {
        val railW = 226f
        val topH = 54f
        val statusH = 26f
        val rail = Box(0f, 0f, railW, height)
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.022) else p.alpha(Color.WHITE, 0.55)
        g.fillRect(0, 0, ceil(railW).toInt(), ceil(height).toInt())
        Draw.line(g, p.glassBorder, railW - 0.5f, 0f, railW - 0.5f, height)

        logo(g, p, Box(20f, 18f, 22f, 22f))
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 15f), p.textPrimary, "Pulse", 50f, 34f)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f), p.textTertiary, "1.1.0", railW - 42f, 33f)

        // The rail must not collide with the footer on 680-760 px windows. Tighten the rhythm
        // instead of clipping items or adding a scrollbar to primary navigation.
        val compact = height < 800f
        val itemH = if (compact) 28f else 32f
        val itemStep = if (compact) 30f else 34f
        val labelStep = if (compact) 14f else 16f
        var y = if (compact) 60f else 66f
        for ((label, items) in groups) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 8.5f), p.textTertiary, label, 20f, y + 8f)
            y += labelStep
            for (item in items) {
                val b = Box(10f, y, railW - 20f, itemH)
                navItem(g, p, b, item, 1f)
                y += itemStep
            }
            y += if (compact) 6f else 10f
        }

        // Footer: the two controls used most, always in the same place.
        val fy = height - 70f
        val theme = Box(14f, fy, 104f, 28f)
        Draw.button(g, p, theme, if (app.dark) "Light mode" else "Dark mode", 1f)
        hit(theme, "Switch to ${if (app.dark) "light" else "dark"} theme") { app.toggleTheme() }
        val pause = Box(126f, fy, 86f, 28f)
        Draw.button(g, p, pause, if (app.paused) "Resume" else "Pause", 1f, primary = !app.paused)
        hit(pause, if (app.paused) "Resume sampling" else "Pause sampling") { app.togglePause() }
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 8.5f), p.textTertiary, "dev.pulse.monitor", 16f, height - 16f)

        topBar(g, p, Box(railW, 0f, width - railW, topH), 1f, false)

        val content = Box(railW, topH, width - railW, height - topH - statusH)
        screens.paint(g, p, content, 1f, false)
        regions += screens.regions
        statusBar(g, p, Box(railW, height - statusH, width - railW, statusH))
        toast(g, p, Box(railW, topH, width - railW, height - topH - statusH))
    }

    private fun phoneFrame(g: Graphics2D, p: Palette, width: Float, height: Float) {
        val topH = 48f
        val navH = 60f
        topBar(g, p, Box(0f, 0f, width, topH), 0.94f, true)
        val content = Box(0f, topH, width, height - topH - navH)
        screens.paint(g, p, content, 0.94f, true)
        regions += screens.regions
        phoneNav(g, p, Box(0f, height - navH, width, navH))
        toast(g, p, content)
        if (phoneMenu) phoneSheet(g, p, width, height)
    }

    private fun topBar(g: Graphics2D, p: Palette, box: Box, s: Float, phone: Boolean) {
        g.color = if (p.isDark) p.alpha(p.raised, 0.72) else p.alpha(Color.WHITE, 0.72)
        g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())
        Draw.line(g, p.glassBorder, box.x, box.bottom - 0.5f, box.right, box.bottom - 0.5f)

        if (phone) {
            menuGlyph(g, p, Box(14f, box.cy - 8f, 18f, 16f))
            hit(Box(0f, 0f, 44f, box.h), "Open all screens") { phoneMenu = !phoneMenu }
            val title = if (app.screen == Screen.PROCESS_DETAIL) "Process" else app.screen.short
            Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 13f), p.textPrimary, Draw.truncate(g, Fonts.derive(Fonts.display, Font.BOLD, 13f), title, 190f), 44f, box.cy + 4.5f)
            val chipW = 52f
            val color = when {
                app.paused -> p.warn
                app.demoMode -> p.info
                else -> p.ok
            }
            Draw.pill(g, p, Box(box.right - chipW - 14f, box.cy - 10f, chipW, 20f),
                if (app.paused) "PAUSED" else if (app.demoMode) "DEMO" else "LIVE", color, p.alpha(color, 0.12), s, p.alpha(color, 0.35))
            return
        }

        // Breadcrumb, deliberately quiet; the screen itself owns the title.
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f), p.textTertiary, "Pulse", box.x + 22f, box.cy + 4f)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10f), p.textDisabled, "/", box.x + 54f, box.cy + 4f)
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f), p.textSecondary, app.screen.title, box.x + 64f, box.cy + 4f)

        val searchW = min(260f, box.w * 0.30f)
        val search = Box(box.cx - searchW / 2, box.cy - 14f, searchW, 28f)
        Draw.well(g, p, search, 8f)
        searchGlyph(g, p, Box(search.x + 10f, search.cy - 5f, 10f, 10f))
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 10.5f), p.textTertiary, "Search or jump to…", search.x + 27f, search.cy + 4f)
        Draw.keycap(g, p, Box(search.right - 38f, search.cy - 8f, 30f, 16f), "⌘K", s)
        hit(search, "Open the command palette") { openPalette() }

        var x = box.right - 14f
        val chipW = 62f
        val color = when {
            app.paused -> p.warn
            app.demoMode -> p.info
            else -> p.ok
        }
        x -= chipW
        Draw.pill(g, p, Box(x, box.cy - 10f, chipW, 20f),
            if (app.paused) "PAUSED" else if (app.demoMode) "DEMO" else "LIVE", color, p.alpha(color, 0.12), s, p.alpha(color, 0.35))
        x -= 34f
        iconButton(g, p, Box(x, box.cy - 13f, 26f, 26f), "theme") { app.toggleTheme() }
        x -= 34f
        iconButton(g, p, Box(x, box.cy - 13f, 26f, 26f), if (app.paused) "play" else "pause") { app.togglePause() }
    }

    private fun statusBar(g: Graphics2D, p: Palette, box: Box) {
        g.color = if (p.isDark) p.alpha(Color.BLACK, 0.28) else p.alpha(Color.WHITE, 0.62)
        g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())
        Draw.line(g, p.glassBorder, box.x, box.y + 0.5f, box.right, box.y + 0.5f)
        val font = Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f)
        Draw.text(g, font, p.textTertiary, "PULSE 1.1.0", box.x + 14f, box.cy + 3f)
        Draw.line(g, p.glassBorder, box.x + 92f, box.cy - 5f, box.x + 92f, box.cy + 5f)
        val noteW = min(230f, box.w * 0.24f)
        Draw.text(g, font, p.textTertiary, Draw.truncate(g, font, app.probeNote, noteW), box.x + 104f, box.cy + 3f)
        if (box.w > 900f) {
            Draw.textCenter(g, font, p.textTertiary, "${app.snapshot.hostname.ifBlank { "unknown host" }} · ${app.snapshot.platform}", box.cx, box.cy + 3f)
        }
        val clock = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        val right = if (box.w < 760f) {
            "${dev.pulse.core.model.Format.percent(app.coveragePct, 0)} · $clock"
        } else {
            "${dev.pulse.core.model.Format.percent(app.coveragePct, 1)} coverage · tick ${dev.pulse.core.model.Format.number(app.lastTickCostMs, 1)} ms · $clock"
        }
        Draw.textRight(g, font, p.textTertiary, right, box.right - 14f, box.cy + 3f)
    }

    private fun navItem(g: Graphics2D, p: Palette, box: Box, item: NavItem, s: Float) {
        val active = app.screen == item.screen || (app.screen == Screen.PROCESS_DETAIL && item.screen == Screen.PROCESSES)
        if (active) {
            g.color = p.alpha(p.accent, if (p.isDark) 0.10 else 0.12)
            g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 9f, 9f))
            g.color = p.accent
            g.fill(RoundRectangle2D.Float(box.x, box.y + 7f, 2.5f, box.h - 14f, 3f, 3f))
        }
        val fg = if (active) p.textPrimary else p.textSecondary
        glyph(g, p, item.glyph, Box(box.x + 10f, box.cy - 8f, 16f, 16f), if (active) p.accent else p.textTertiary)
        Draw.text(g, Fonts.derive(Fonts.display, if (active) Font.BOLD else Font.PLAIN, 11.5f * s), fg, item.screen.title, box.x + 36f, box.cy + 4f)
        hit(box, item.screen.title) {
            app.navigate(item.screen)
            phoneMenu = false
        }
    }

    private fun phoneNav(g: Graphics2D, p: Palette, box: Box) {
        g.color = if (p.isDark) p.alpha(p.raised, 0.90) else p.alpha(Color.WHITE, 0.94)
        g.fillRect(box.x.toInt(), box.y.toInt(), ceil(box.w).toInt(), ceil(box.h).toInt())
        Draw.line(g, p.glassBorder, box.x, box.y + 0.5f, box.right, box.y + 0.5f)
        val items = listOf(
            Screen.OVERVIEW to Glyph.OVERVIEW,
            Screen.CPU to Glyph.CPU,
            Screen.MEMORY to Glyph.MEMORY,
            Screen.NETWORK to Glyph.NETWORK
        )
        val cellW = box.w / (items.size + 1)
        for ((i, item) in items.withIndex()) {
            val cx = box.x + cellW * i + cellW / 2
            val active = app.screen == item.first
            glyph(g, p, item.second, Box(cx - 9f, box.y + 12f, 18f, 18f), if (active) p.accent else p.textTertiary)
            Draw.textCenter(g, Fonts.derive(Fonts.display, if (active) Font.BOLD else Font.PLAIN, 8.5f), if (active) p.textPrimary else p.textTertiary, item.first.short, cx, box.y + 44f)
            hit(Box(box.x + cellW * i, box.y, cellW, box.h), item.first.title) { app.navigate(item.first) }
        }
        val cx = box.x + cellW * items.size + cellW / 2
        val active = app.screen !in items.map { it.first } && app.screen != Screen.PROCESS_DETAIL
        menuGlyph(g, p, Box(cx - 9f, box.y + 13f, 18f, 14f), if (active) p.accent else p.textTertiary)
        Draw.textCenter(g, Fonts.derive(Fonts.display, if (active) Font.BOLD else Font.PLAIN, 8.5f), if (active) p.textPrimary else p.textTertiary, "More", cx, box.y + 44f)
        hit(Box(cx - cellW / 2, box.y, cellW, box.h), "All screens") { phoneMenu = true }
    }

    private fun phoneSheet(g: Graphics2D, p: Palette, width: Float, height: Float) {
        val old = g.composite
        g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f)
        g.color = Color.BLACK
        g.fillRect(0, 0, ceil(width).toInt(), ceil(height).toInt())
        g.composite = old
        val box = Box(12f, height * 0.16f, width - 24f, height * 0.70f)
        Draw.glass(g, p, box, 18f, strong = true)
        Draw.text(g, Fonts.derive(Fonts.display, Font.BOLD, 16f), p.textPrimary, "All screens", box.x + 18f, box.y + 28f)
        var y = box.y + 46f
        for (group in groups) {
            for (item in group.second) {
                if (y > box.bottom - 34f) break
                val active = app.screen == item.screen
                if (active) {
                    g.color = p.alpha(p.accent, 0.10)
                    g.fill(RoundRectangle2D.Float(box.x + 10f, y, box.w - 20f, 30f, 8f, 8f))
                }
                glyph(g, p, item.glyph, Box(box.x + 20f, y + 8f, 15f, 15f), if (active) p.accent else p.textTertiary)
                Draw.text(g, Fonts.derive(Fonts.display, if (active) Font.BOLD else Font.PLAIN, 11.5f), p.textPrimary, item.screen.title, box.x + 46f, y + 20f)
                val b = Box(box.x + 10f, y, box.w - 20f, 30f)
                hit(b, item.screen.title) { app.navigate(item.screen); phoneMenu = false }
                y += 32f
            }
        }
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f), p.textTertiary, "Tap outside to close", box.x + 18f, box.bottom - 12f)
        hit(Box(0f, 0f, width, box.y), "Close sheet") { phoneMenu = false }
        hit(Box(0f, box.bottom, width, height - box.bottom), "Close sheet") { phoneMenu = false }
    }

    private fun toast(g: Graphics2D, p: Palette, box: Box) {
        screens.toast(g, p, box, 1f)
    }

    // ------------------------------------------------------------------ command palette

    fun openPalette() {
        app.commandPalette = true
        app.commandQuery = ""
        app.commandIndex = 0
    }

    fun closePalette() {
        app.commandPalette = false
    }

    data class Command(val title: String, val hint: String, val group: String, val run: () -> Unit)

    fun commands(query: String): List<Command> {
        val all = ArrayList<Command>()
        for (group in groups) for (item in group.second) {
            all += Command(item.screen.title, "Open screen", "Navigate") {
                app.navigate(item.screen)
            }
        }
        all += Command("Toggle theme", if (app.dark) "Dark → light" else "Light → dark", "Actions") { app.toggleTheme() }
        all += Command(if (app.paused) "Resume sampling" else "Pause sampling", "Space", "Actions") { app.togglePause() }
        all += Command("Export 7-day bundle", ".pulsez", "Data") { app.notify(app.exportBundle(7)) }
        all += Command("Back up to folder", app.backupPath.substringAfterLast('/'), "Data") { app.notify(app.backupNow(), ToastKind.OK) }
        all += Command("Sync now", app.remoteKind, "Data") { app.notify(app.syncNow()) }
        all += Command("Use live data", "leave demo mode", "Demo") { app.setDemo(false) }
        for (sc in ScenarioLibrary.all) {
            all += Command("Demo: ${sc.title}", sc.description, "Demo") { app.pickScenario(sc.id) }
        }
        val q = query.trim()
        if (q.isEmpty()) return all
        val words = q.lowercase().split(' ')
        return all.filter { c -> words.all { c.title.lowercase().contains(it) || c.group.lowercase().contains(it) || c.hint.lowercase().contains(it) } }
            .sortedBy { c -> if (c.title.lowercase().startsWith(q.lowercase())) 0 else 1 }
    }

    private fun paletteOverlay(g: Graphics2D, p: Palette, width: Float, height: Float) {
        if (!app.commandPalette) return
        val old = g.composite
        g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.52f)
        g.color = Color.BLACK
        g.fillRect(0, 0, ceil(width).toInt(), ceil(height).toInt())
        g.composite = old
        val w = min(560f, width - 40f)
        val h = min(430f, height - 80f)
        val box = Box(width / 2 - w / 2, height * 0.14f, w, h)
        Draw.glass(g, p, box, 18f, strong = true)
        val input = Box(box.x + 14f, box.y + 14f, box.w - 28f, 40f)
        Draw.well(g, p, input, 10f)
        searchGlyph(g, p, Box(input.x + 12f, input.cy - 6f, 12f, 12f))
        val shown = if (app.commandQuery.isEmpty()) "Type a screen or an action…" else app.commandQuery
        Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 13f), if (app.commandQuery.isEmpty()) p.textTertiary else p.textPrimary, shown, input.x + 34f, input.cy + 5f)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 9f), p.textTertiary, "ESC", input.right - 10f, input.cy + 4f)

        val results = commands(app.commandQuery)
        val index = app.commandIndex.coerceIn(0, max(0, results.size - 1))
        var y = input.bottom + 10f
        val rowH = 34f
        val maxRows = ((box.bottom - 44f - y) / rowH).toInt().coerceAtLeast(1)
        val visible = results.take(maxRows)
        var lastGroup = ""
        for ((i, c) in visible.withIndex()) {
            if (i >= maxRows) break
            val b = Box(box.x + 10f, y, box.w - 20f, rowH)
            if (i == index) {
                g.color = p.alpha(p.accent, 0.12)
                g.fill(RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 8f, 8f))
                g.color = p.accent
                g.fill(RoundRectangle2D.Float(b.x, b.y + 7f, 2.2f, b.h - 14f, 2f, 2f))
            }
            if (c.group != lastGroup) {
                lastGroup = c.group
            }
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11.5f), if (i == index) p.textPrimary else p.textSecondary, c.title, b.x + 16f, b.cy + 4f)
            Draw.textRight(g, Fonts.derive(Fonts.display, Font.PLAIN, 9f), p.textTertiary, c.hint, b.right - 12f, b.cy + 4f)
            hit(b, c.title) { c.run(); closePalette() }
            y += rowH
        }
        if (results.isEmpty()) {
            Draw.text(g, Fonts.derive(Fonts.display, Font.PLAIN, 11f), p.textTertiary, "No match. Try “cpu”, “theme” or “backup”.", box.x + 24f, y + 20f)
        }
        Draw.line(g, p.glassBorder, box.x + 14f, box.bottom - 32f, box.right - 14f, box.bottom - 32f)
        Draw.text(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f), p.textTertiary, "↑ ↓ move    ↵ run    esc close", box.x + 16f, box.bottom - 12f)
        Draw.textRight(g, Fonts.derive(Fonts.mono, Font.PLAIN, 8.5f), p.textTertiary, "${results.size} commands", box.right - 16f, box.bottom - 12f)
        hit(Box(0f, 0f, width, box.y), "Close palette") { closePalette() }
        hit(Box(0f, box.bottom, width, height - box.bottom), "Close palette") { closePalette() }
    }

    // ------------------------------------------------------------------ input

    fun click(x: Float, y: Float) {
        val hit = regions.lastOrNull { it.box.contains(x.toDouble(), y.toDouble()) } ?: return
        runCatching { hit.onClick() }
    }

    fun hover(x: Float, y: Float) {
        hovered = regions.lastOrNull { it.box.contains(x.toDouble(), y.toDouble()) }
    }

    fun key(code: Int, modifiers: Int, char: Char): Boolean {
        val menu = (modifiers and KeyEvent.CTRL_DOWN_MASK) != 0 || (modifiers and KeyEvent.META_DOWN_MASK) != 0
        if (menu && (code == KeyEvent.VK_K || code == KeyEvent.VK_P)) {
            if (app.commandPalette) closePalette() else openPalette()
            return true
        }
        if (app.commandPalette) {
            when (code) {
                KeyEvent.VK_ESCAPE -> { closePalette(); return true }
                KeyEvent.VK_UP -> { app.commandIndex = (app.commandIndex - 1).coerceAtLeast(0); return true }
                KeyEvent.VK_DOWN -> {
                    val n = commands(app.commandQuery).size
                    app.commandIndex = (app.commandIndex + 1).coerceAtMost(max(0, n - 1)); return true
                }
                KeyEvent.VK_ENTER -> {
                    val list = commands(app.commandQuery)
                    list.getOrNull(app.commandIndex)?.run?.invoke()
                    closePalette(); return true
                }
                KeyEvent.VK_BACK_SPACE -> {
                    app.commandQuery = app.commandQuery.dropLast(1); app.commandIndex = 0; return true
                }
            }
            if (!char.isISOControl()) {
                app.commandQuery += char
                app.commandIndex = 0
                return true
            }
            return false
        }
        if (menu) return false
        when (code) {
            KeyEvent.VK_ESCAPE -> {
                if (phoneMenu) phoneMenu = false
                else if (app.screen == Screen.PROCESS_DETAIL) app.back()
                return true
            }
            KeyEvent.VK_T -> { app.toggleTheme(); return true }
            KeyEvent.VK_SPACE -> { app.togglePause(); return true }
            KeyEvent.VK_LEFT -> { app.back(); return true }
            KeyEvent.VK_1 -> { app.navigate(Screen.OVERVIEW); return true }
            KeyEvent.VK_2 -> { app.navigate(Screen.CPU); return true }
            KeyEvent.VK_3 -> { app.navigate(Screen.MEMORY); return true }
            KeyEvent.VK_4 -> { app.navigate(Screen.NETWORK); return true }
            KeyEvent.VK_5 -> { app.navigate(Screen.PROCESSES); return true }
        }
        return false
    }

    fun typeChar(c: Char) {
        if (app.commandPalette) {
            if (!c.isISOControl()) {
                app.commandQuery += c
                app.commandIndex = 0
            }
        }
    }

    fun hit(box: Box, tip: String, onClick: () -> Unit) {
        regions += Region(box, tip, onClick)
    }

    // ------------------------------------------------------------------ glyphs

    private fun logo(g: Graphics2D, p: Palette, box: Box) {
        val old = g.paint
        g.paint = java.awt.GradientPaint(box.x, box.y, p.accent, box.right, box.bottom, p.accent2)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 7f, 7f))
        g.paint = old
        val path = Path2D.Float()
        path.moveTo(box.x + 5f, box.cy)
        path.lineTo(box.x + 9f, box.cy)
        path.lineTo(box.x + 11.5f, box.y + 5f)
        path.lineTo(box.x + 14.5f, box.bottom - 4f)
        path.lineTo(box.x + 17f, box.cy)
        path.lineTo(box.right - 4f, box.cy)
        g.color = Color(0x04, 0x06, 0x0A, 235)
        g.stroke = BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(path)
    }

    private fun glyph(g: Graphics2D, p: Palette, glyph: Glyph, box: Box, color: Color) {
        g.color = color
        g.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val x = box.x
        val y = box.y
        val w = box.w
        val h = box.h
        when (glyph) {
            Glyph.OVERVIEW -> {
                val c = w / 2 - 1.5f
                g.draw(RoundRectangle2D.Float(x, y, c, c, 2f, 2f))
                g.draw(RoundRectangle2D.Float(x + c + 3f, y, c, c, 2f, 2f))
                g.draw(RoundRectangle2D.Float(x, y + c + 3f, c, c, 2f, 2f))
                g.draw(RoundRectangle2D.Float(x + c + 3f, y + c + 3f, c, c, 2f, 2f))
            }
            Glyph.CPU -> {
                g.draw(RoundRectangle2D.Float(x + 3f, y + 3f, w - 6f, h - 6f, 3f, 3f))
                g.draw(RoundRectangle2D.Float(x + 6f, y + 6f, w - 12f, h - 12f, 1.5f, 1.5f))
                for (i in 0..2) {
                    val o = 5f + i * 3f
                    g.drawLine((x + o).toInt(), y.toInt(), (x + o).toInt(), (y + 3f).toInt())
                    g.drawLine((x + o).toInt(), (y + h - 3f).toInt(), (x + o).toInt(), (y + h).toInt())
                    g.drawLine(x.toInt(), (y + o).toInt(), (x + 3f).toInt(), (y + o).toInt())
                    g.drawLine((x + w - 3f).toInt(), (y + o).toInt(), (x + w).toInt(), (y + o).toInt())
                }
            }
            Glyph.MEMORY -> {
                g.draw(RoundRectangle2D.Float(x + 2f, y + 3f, w - 4f, h - 6f, 2f, 2f))
                for (i in 0..2) {
                    g.drawLine((x + 5f + i * 3.4f).toInt(), (y + 7f).toInt(), (x + 5f + i * 3.4f).toInt(), (y + h - 7f).toInt())
                }
            }
            Glyph.GPU -> {
                g.draw(RoundRectangle2D.Float(x + 1f, y + 3f, w - 3f, h - 7f, 2f, 2f))
                g.draw(Ellipse2D.Float(x + 5f, y + 6f, 6f, 6f))
                g.drawLine((x + 2f).toInt(), (y + h - 1f).toInt(), (x + 7f).toInt(), (y + h - 1f).toInt())
            }
            Glyph.STORAGE -> {
                g.draw(RoundRectangle2D.Float(x + 3f, y + 2f, w - 6f, 5f, 2f, 2f))
                g.draw(RoundRectangle2D.Float(x + 3f, y + 9f, w - 6f, 5f, 2f, 2f))
                g.drawLine((x + 6f).toInt(), (y + 4f).toInt(), (x + 8f).toInt(), (y + 4f).toInt())
                g.drawLine((x + 6f).toInt(), (y + 11f).toInt(), (x + 8f).toInt(), (y + 11f).toInt())
            }
            Glyph.NETWORK -> {
                val cx = x + w / 2
                g.drawLine((cx).toInt(), (y + 2f).toInt(), (cx).toInt(), (y + h - 2f).toInt())
                g.drawLine((cx).toInt(), (y + 3f).toInt(), (x + 3f).toInt(), (y + 8f).toInt())
                g.drawLine((cx).toInt(), (y + 3f).toInt(), (x + w - 3f).toInt(), (y + 8f).toInt())
                g.drawLine((cx).toInt(), (y + h - 3f).toInt(), (x + 3f).toInt(), (y + h - 8f).toInt())
                g.drawLine((cx).toInt(), (y + h - 3f).toInt(), (x + w - 3f).toInt(), (y + h - 8f).toInt())
            }
            Glyph.PROCESSES -> {
                for (i in 0..2) {
                    val yy = y + 3f + i * 5f
                    g.draw(Ellipse2D.Float(x + 2f, yy, 2.5f, 2.5f))
                    g.drawLine((x + 7f).toInt(), (yy + 1.2f).toInt(), (x + w - 2f).toInt(), (yy + 1.2f).toInt())
                }
            }
            Glyph.SPECS -> {
                val path = Path2D.Float()
                path.moveTo(x + 3f, y + 2f); path.lineTo(x + w - 5f, y + 2f); path.lineTo(x + w - 2f, y + 5f)
                path.lineTo(x + w - 2f, y + h - 2f); path.lineTo(x + 3f, y + h - 2f); path.closePath()
                g.draw(path)
                for (i in 0..2) g.drawLine((x + 5f).toInt(), (y + 6f + i * 3f).toInt(), (x + w - 6f).toInt(), (y + 6f + i * 3f).toInt())
            }
            Glyph.HISTORY -> {
                g.draw(Ellipse2D.Float(x + 2f, y + 2f, w - 4f, h - 4f))
                g.drawLine((x + w / 2).toInt(), (y + 5f).toInt(), (x + w / 2).toInt(), (y + h / 2).toInt())
                g.drawLine((x + w / 2).toInt(), (y + h / 2).toInt(), (x + w - 5f).toInt(), (y + h / 2 + 3f).toInt())
            }
            Glyph.INSIGHTS -> {
                g.draw(Ellipse2D.Float(x + 4f, y + 2f, w - 8f, h - 6f))
                g.drawLine((x + w / 2).toInt(), (y + h - 3f).toInt(), (x + w / 2).toInt(), (y + h).toInt())
            }
            Glyph.ALERTS -> {
                val path = Path2D.Float()
                path.moveTo(x + 3f, y + h - 4f)
                path.curveTo(x + 4f, y + h - 8f, x + 4f, y + 3f, x + w / 2, y + 2f)
                path.curveTo(x + w - 4f, y + 3f, x + w - 4f, y + h - 8f, x + w - 3f, y + h - 4f)
                path.closePath()
                g.draw(path)
                g.draw(Ellipse2D.Float(x + w / 2 - 1.5f, y + h - 3f, 3f, 3f))
            }
            Glyph.DATA -> {
                g.draw(Ellipse2D.Float(x + 3f, y + 3f, w - 6f, 5f))
                g.draw(Ellipse2D.Float(x + 3f, y + 8f, w - 6f, 5f))
                g.drawLine((x + 3f).toInt(), (y + 5f).toInt(), (x + 3f).toInt(), (y + 10f).toInt())
            }
            Glyph.SETTINGS -> {
                g.draw(Ellipse2D.Float(x + 5f, y + 5f, w - 10f, h - 10f))
                g.draw(Ellipse2D.Float(x + w / 2 - 1.5f, y + h / 2 - 1.5f, 3f, 3f))
                g.drawLine((x + w / 2).toInt(), (y + 1f).toInt(), (x + w / 2).toInt(), (y + 4f).toInt())
                g.drawLine((x + w / 2).toInt(), (y + h - 4f).toInt(), (x + w / 2).toInt(), (y + h - 1f).toInt())
                g.drawLine((x + 1f).toInt(), (y + h / 2).toInt(), (x + 4f).toInt(), (y + h / 2).toInt())
                g.drawLine((x + w - 4f).toInt(), (y + h / 2).toInt(), (x + w - 1f).toInt(), (y + h / 2).toInt())
            }
            Glyph.DIAGNOSTICS -> {
                g.draw(Ellipse2D.Float(x + 3f, y + 2f, w - 7f, h - 7f))
                g.drawLine((x + w - 4f).toInt(), (y + h - 4f).toInt(), (x + w).toInt(), (y + h).toInt())
                g.drawLine((x + 6f).toInt(), (y + 7f).toInt(), (x + 9f).toInt(), (y + 10f).toInt())
            }
            Glyph.HUD -> {
                g.draw(RoundRectangle2D.Float(x + 1f, y + 4f, w - 2f, h - 8f, 2f, 2f))
                g.drawLine((x + 5f).toInt(), (y + 8f).toInt(), (x + 9f).toInt(), (y + 8f).toInt())
                g.drawLine((x + 5f).toInt(), (y + 11f).toInt(), (x + 12f).toInt(), (y + 11f).toInt())
            }
        }
    }

    private fun searchGlyph(g: Graphics2D, p: Palette, box: Box) {
        g.color = p.textTertiary
        g.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Ellipse2D.Float(box.x, box.y, box.w - 3f, box.h - 3f))
        g.drawLine((box.right - 3f).toInt(), (box.bottom - 3f).toInt(), box.right.toInt(), box.bottom.toInt())
    }

    private fun menuGlyph(g: Graphics2D, p: Palette, box: Box, color: Color? = null) {
        g.color = color ?: p.textSecondary
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (i in 0..2) g.drawLine(box.x.toInt(), (box.y + i * box.h / 2f).toInt(), box.right.toInt(), (box.y + i * box.h / 2f).toInt())
    }

    private fun iconButton(g: Graphics2D, p: Palette, box: Box, kind: String, onClick: () -> Unit) {
        g.color = if (p.isDark) p.alpha(Color.WHITE, 0.04) else p.alpha(p.textPrimary, 0.04)
        g.fill(RoundRectangle2D.Float(box.x, box.y, box.w, box.h, 8f, 8f))
        g.color = p.glassBorder
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float(box.x + 0.5f, box.y + 0.5f, box.w - 1, box.h - 1, 8f, 8f))
        g.color = p.textSecondary
        g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        when (kind) {
            "theme" -> {
                g.draw(Ellipse2D.Float(box.cx - 6f, box.cy - 6f, 12f, 12f))
                g.color = p.alpha(p.textSecondary, 0.35)
                g.fill(Ellipse2D.Float(box.cx - 6f, box.cy - 6f, 12f, 12f))
                g.color = p.textSecondary
                g.fill(Ellipse2D.Float(box.cx - 8f, box.cy - 8f, 12f, 12f))
            }
            "pause" -> {
                g.drawLine((box.cx - 3f).toInt(), (box.cy - 6f).toInt(), (box.cx - 3f).toInt(), (box.cy + 6f).toInt())
                g.drawLine((box.cx + 3f).toInt(), (box.cy - 6f).toInt(), (box.cx + 3f).toInt(), (box.cy + 6f).toInt())
            }
            "play" -> {
                val path = Path2D.Float()
                path.moveTo(box.cx - 4f, box.cy - 6f); path.lineTo(box.cx + 6f, box.cy); path.lineTo(box.cx - 4f, box.cy + 6f)
                path.closePath(); g.fill(path)
            }
        }
        hit(box, kind) { onClick() }
    }
}
