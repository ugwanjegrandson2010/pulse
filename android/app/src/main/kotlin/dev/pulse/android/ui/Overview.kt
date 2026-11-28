package dev.pulse.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pulse.android.PulseMonitor
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.Snapshot

/**
 * The Android overview. Deliberately small: live CPU, memory, storage and battery, plus an
 * honest statement of what Android will not let an app see.
 */
@Composable
fun Overview(monitor: PulseMonitor) {
    val snapshot by monitor.snapshot.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Pulse",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "${snapshot.hostname} · ${snapshot.platform}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        MetricCard("CPU", snapshot, "cpu.total.pct", MetricKind.PERCENT)
        MetricCard(
            "Memory",
            snapshot,
            "mem.used.bytes",
            MetricKind.BYTES,
            secondary = snapshot.value("mem.total.bytes")
        )
        MetricCard("Storage", snapshot, "vol.root.used.pct", MetricKind.PERCENT)
        MetricCard("Battery", snapshot, "power.battery.pct", MetricKind.PERCENT)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "What Android will not show",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "There is no process table: an unprivileged app cannot see other apps' " +
                        "processes, so Pulse shows none rather than a partial list. " +
                        "Memory-module, GPU and firmware detail are not exposed either.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "History is kept for this session only — a persistent Android store is not " +
                        "written yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private enum class MetricKind { PERCENT, BYTES }

@Composable
private fun MetricCard(
    title: String,
    snapshot: Snapshot,
    series: String,
    kind: MetricKind,
    secondary: Double? = null
) {
    val reading = snapshot.reading(series)
    val value = reading.value
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (value == null) {
                    Text(
                        reasonOf(reading.state),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = when {
                    value == null -> "n/a"
                    kind == MetricKind.PERCENT -> Format.percent(value, 1)
                    secondary != null && secondary > 0.0 -> "${Format.bytes(value)} / ${Format.bytes(secondary)}"
                    else -> Format.bytes(value)
                },
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                color = when {
                    value == null -> MaterialTheme.colorScheme.onSurfaceVariant
                    kind == MetricKind.PERCENT && value >= 90.0 -> MaterialTheme.colorScheme.error
                    kind == MetricKind.PERCENT && value >= 70.0 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
        }
    }
}

/** Never invent a number: an unavailable series says why. */
private fun reasonOf(state: MetricState): String = when (state) {
    is MetricState.Unavailable -> state.reason
    is MetricState.Error -> state.message
    MetricState.Stale -> "stale"
    MetricState.Ok -> "waiting for the first sample"
}
