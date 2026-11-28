package dev.pulse.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The same palette as the desktop app's Obsidian Glass theme, so the phone build looks like the
 * same product rather than a generic Android app.
 */
private val PulseDark = darkColorScheme(
    primary = Color(0xFF56C8FC),
    secondary = Color(0xFFA88CFA),
    tertiary = Color(0xFF40C896),
    background = Color(0xFF07080C),
    surface = Color(0xFF10131B),
    surfaceVariant = Color(0xFF1F2330),
    onPrimary = Color(0xFF04202C),
    onSecondary = Color(0xFF160B33),
    onBackground = Color(0xFFE6EAF0),
    onSurface = Color(0xFFE6EAF0),
    onSurfaceVariant = Color(0xFF8A96A6),
    error = Color(0xFFF87474),
    outline = Color(0xFF2C3340)
)

@Composable
fun PulseTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = PulseDark, content = content)
}
