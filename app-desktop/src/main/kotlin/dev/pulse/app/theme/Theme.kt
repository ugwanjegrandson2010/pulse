package dev.pulse.app.theme

import java.awt.Color
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.io.File
import java.util.Locale

/**
 * Obsidian Glass tokens from `pulse-09-design-system.md`. Two complete palettes, not an
 * inversion: in light mode the glass turns milky and the shadows soften.
 */
data class Palette(
    val name: String,
    val base: Color,
    val raised: Color,
    val sunken: Color,
    val glassTint: Color,
    val glassTintStrong: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textDisabled: Color,
    val accent: Color,
    val accent2: Color,
    val accent3: Color,
    val ok: Color,
    val warn: Color,
    val danger: Color,
    val info: Color,
    val shadow: Color,
    val isDark: Boolean
) {
    val series: List<Color> = listOf(
        accent, accent2, accent3,
        Color(0xFB, 0xBF, 0x24), Color(0xFB, 0x71, 0x85), Color(0x60, 0xA5, 0xFA),
        Color(0xF4, 0x72, 0xB6), Color(0x2D, 0xD4, 0xBF)
    )

    fun mix(a: Color, b: Color, t: Double): Color {
        val k = t.coerceIn(0.0, 1.0)
        return Color(
            (a.red + (b.red - a.red) * k).toInt(),
            (a.green + (b.green - a.green) * k).toInt(),
            (a.blue + (b.blue - a.blue) * k).toInt(),
            (a.alpha + (b.alpha - a.alpha) * k).toInt()
        )
    }

    fun alpha(c: Color, a: Double): Color = Color(c.red, c.green, c.blue, (a * 255).toInt().coerceIn(0, 255))
}

object Palettes {
    val dark = Palette(
        name = "Dark",
        base = Color(0x07, 0x08, 0x0C),
        raised = Color(0x0C, 0x0E, 0x14),
        sunken = Color(0x04, 0x05, 0x08),
        glassTint = Color(255, 255, 255, 14),
        glassTintStrong = Color(255, 255, 255, 22),
        glassBorder = Color(255, 255, 255, 26),
        glassHighlight = Color(255, 255, 255, 36),
        textPrimary = Color(0xEC, 0xEE, 0xF3),
        textSecondary = Color(0xA7, 0xAD, 0xBB),
        textTertiary = Color(0x6C, 0x73, 0x85),
        textDisabled = Color(0x46, 0x4C, 0x5C),
        accent = Color(0x22, 0xD3, 0xEE),
        accent2 = Color(0xA7, 0x8B, 0xFA),
        accent3 = Color(0xA3, 0xE6, 0x35),
        ok = Color(0x34, 0xD3, 0x99),
        warn = Color(0xFB, 0xBF, 0x24),
        danger = Color(0xFB, 0x71, 0x85),
        info = Color(0x60, 0xA5, 0xFA),
        shadow = Color(0, 0, 0, 120),
        isDark = true
    )

    val light = Palette(
        name = "Light",
        base = Color(0xF4, 0xF6, 0xFA),
        raised = Color(0xFF, 0xFF, 0xFF),
        sunken = Color(0xE9, 0xED, 0xF4),
        glassTint = Color(255, 255, 255, 158),
        glassTintStrong = Color(255, 255, 255, 210),
        glassBorder = Color(10, 16, 30, 20),
        glassHighlight = Color(255, 255, 255, 230),
        textPrimary = Color(0x0E, 0x12, 0x20),
        textSecondary = Color(0x4B, 0x54, 0x68),
        textTertiary = Color(0x76, 0x7F, 0x93),
        textDisabled = Color(0xA7, 0xAE, 0xBC),
        accent = Color(0x08, 0x91, 0xB2),
        accent2 = Color(0x7C, 0x3A, 0xED),
        accent3 = Color(0x65, 0xA3, 0x0D),
        ok = Color(0x05, 0x96, 0x69),
        warn = Color(0xB4, 0x53, 0x09),
        danger = Color(0xDC, 0x26, 0x3E),
        info = Color(0x25, 0x63, 0xEB),
        shadow = Color(20, 30, 60, 40),
        isDark = false
    )

    fun of(dark: Boolean): Palette = if (dark) Palettes.dark else Palettes.light
}

/**
 * Bundled Inter and JetBrains Mono, with an honest fallback chain. If the TTFs are missing the
 * app still renders (logical Dialog/Monospaced) rather than refusing to start.
 */
object Fonts {

    private var ready = false
    private val families = HashMap<String, Font>()

    val display: Font get() = family("Inter")
    val mono: Font get() = family("JetBrains Mono")

    private fun family(name: String): Font {
        ensureLoaded()
        return families[name] ?: Font(name, Font.PLAIN, 12)
    }

    @Synchronized
    private fun ensureLoaded() {
        if (ready) return
        ready = true
        val dirs = listOf(
            File(System.getProperty("pulse.assets", "assets"), "fonts"),
            File("assets/fonts"),
            File("../assets/fonts"),
            File(System.getProperty("user.home"), ".local/share/pulse/fonts")
        )
        val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            for (file in dir.listFiles { f -> f.name.endsWith(".ttf", true) || f.name.endsWith(".otf", true) } ?: emptyArray()) {
                runCatching {
                    val font = Font.createFont(Font.TRUETYPE_FONT, file)
                    ge.registerFont(font)
                    val key = if (font.family.lowercase(Locale.ROOT).contains("mono")) "JetBrains Mono" else "Inter"
                    // createFont reports every weight as PLAIN. Use the Regular file as the family
                    // base so deriveFont(BOLD) stays a real weight change instead of being stuck on
                    // whichever TTF happened to be listed last.
                    if (key !in families || file.name.contains("Regular", true)) families[key] = font
                }
            }
        }
        // Jar/classpath copy of the bundled fonts, so a packaged build is self-contained.
        val bundled = listOf(
            "Inter-Regular.ttf", "Inter-Medium.ttf", "Inter-SemiBold.ttf", "Inter-Bold.ttf",
            "JetBrainsMono-Regular.ttf", "JetBrainsMono-Medium.ttf", "JetBrainsMono-Bold.ttf"
        )
        for (name in bundled) {
            runCatching {
                Fonts::class.java.getResourceAsStream("/fonts/$name")?.use { input ->
                    val font = Font.createFont(Font.TRUETYPE_FONT, input)
                    ge.registerFont(font)
                    val key = if (name.startsWith("JetBrains")) "JetBrains Mono" else "Inter"
                    if (key !in families || name.contains("Regular", true)) families[key] = font
                }
            }
        }
        // Register a deliberate fallback if the bundle was not shipped.
        if (!families.containsKey("Inter")) families["Inter"] = Font("Dialog", Font.PLAIN, 12)
        if (!families.containsKey("JetBrains Mono")) families["JetBrains Mono"] = Font("Monospaced", Font.PLAIN, 12)
    }

    fun derive(base: Font, style: Int, size: Float): Font = base.deriveFont(style, size)

    /** Cached text width, used heavily by the table and the charts. */
    fun width(g: java.awt.Graphics2D, font: Font, text: String): Int {
        g.font = font
        return g.fontMetrics.stringWidth(text)
    }

    fun hints(g: java.awt.Graphics2D) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    }
}
