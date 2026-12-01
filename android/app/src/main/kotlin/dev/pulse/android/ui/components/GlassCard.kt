package dev.pulse.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Obsidian Glass: the card every screen is built from.
 *
 * Three layers produce the glass, none of them a real blur — `RenderEffect` blur is unavailable
 * below API 31 and this build ships to API 26, so the look is done with translucency over the
 * page background plus a top-lit gradient and a hairline highlight. That is a deliberate choice
 * to get the same result on every supported device rather than a different app on old ones.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    corner: Dp = 20.dp,
    header: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0x33FFFFFF),
                        Color(0x14FFFFFF),
                        Color(0x0AFFFFFF)
                    )
                )
            )
            .border(1.dp, Color(0x2EFFFFFF), shape)
            .padding(16.dp)
    ) {
        if (header != null) {
            header()
            androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

/** A small uppercase section label, the same way the desktop app titles a panel. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.Text(
        text = text.uppercase(),
        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        color = Color(0xFF8A96A6),
        modifier = modifier
    )
}
