package dev.pulse.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pulse.android.probe.CapState
import dev.pulse.android.probe.Capability
import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Unit as MetricUnit

/**
 * The honesty primitives: one composable per possible state of a number.
 *
 * There are exactly four things a metric can be, and the UI is not allowed to blur them into a
 * single "—" (pulse-10 §7):
 *   Ok      → the value, with its unit, from the registry — never a bare number.
 *   Stale   → the value, visibly older.
 *   Error   → nothing, plus the rejection reason.
 *   Unavail → nothing, plus *why* and, where there is one, *what would unlock it*.
 */
@Composable
fun ValueText(
    reading: Reading?,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    fallback: String = "—"
) {
    val def = reading?.let { MetricRegistry.defOrNull(it.series) }
    val state = reading?.state
    // A local val rather than `reading.value`: the value lives in another module, so the compiler
    // will not smart-cast it, and re-reading a property of an immutable local is free anyway.
    val value = reading?.value
    val text = when {
        reading == null -> fallback
        value == null -> fallback
        state is MetricState.Error -> fallback
        else -> Format.auto(value, def?.unit ?: MetricUnit.COUNT, def?.precision ?: 1)
    }
    Text(
        text = text,
        style = if (big) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = when (state) {
            is MetricState.Error -> MaterialTheme.colorScheme.error
            is MetricState.Stale -> MaterialTheme.colorScheme.onSurfaceVariant
            is MetricState.Unavailable -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** Why a number is missing. Rendered whenever a reading exists but carries no value. */
@Composable
fun UnavailableNote(reason: String, modifier: Modifier = Modifier, unlock: String? = null) {
    Column(modifier = modifier) {
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (unlock != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = unlock,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF56C8FC)
            )
        }
    }
}

/** A labelled number, the atom of every card on Overview. */
@Composable
fun StatTile(
    label: String,
    reading: Reading?,
    modifier: Modifier = Modifier,
    icon: IconKind? = null,
    accent: Color = Color(0xFF56C8FC)
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                PulseIcon(icon, Modifier.size(14.dp), tint = accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(6.dp))
        val value = reading?.value
        if (reading == null || value == null) {
            Text(
                text = "—",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = Format.auto(
                    value,
                    MetricRegistry.defOrNull(reading.series)?.unit ?: MetricUnit.COUNT,
                    MetricRegistry.defOrNull(reading.series)?.precision ?: 1
                ),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** The dot-and-word used to explain a data source's state in the Data coverage list. */
@Composable
fun CapabilityChip(capability: Capability, modifier: Modifier = Modifier) {
    val dot = when (capability.state) {
        CapState.OK -> Color(0xFF40C896)
        CapState.DENIED -> Color(0xFFF87474)
        CapState.ELEVATED -> Color(0xFFA88CFA)
        CapState.UNSUPPORTED -> Color(0xFF8A96A6)
    }
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Spacer(
            Modifier
                .padding(top = 5.dp)
                .size(8.dp)
                .clip(CircleShape)
                .background(dot)
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text = capability.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = capability.why,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (capability.unlock != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = capability.unlock,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF56C8FC)
                )
            }
        }
    }
}

/** A quiet inline pill for provenance and tier markers. */
@Composable
fun TagPill(text: String, modifier: Modifier = Modifier, tint: Color = Color(0xFFA88CFA)) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tint,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** A tappable row that leads to a secondary screen (Hardware, Alerts, coverage detail). */
@Composable
fun LinkCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x1AFFFFFF))
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Horizontal list of tiles used across Overview and Hardware. */
@Composable
fun TileRow(
    items: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
    arrangement: Arrangement.Horizontal = Arrangement.spacedBy(10.dp)
) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
        items.forEach { tile -> tile() }
    }
}
