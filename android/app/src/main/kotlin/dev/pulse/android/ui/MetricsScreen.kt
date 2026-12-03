package dev.pulse.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.nav.Destination
import dev.pulse.android.ui.components.CapabilityChip
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.IconKind
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.android.ui.components.Sparkline
import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricGroup
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Unit as MetricUnit

/**
 * Metrics: the full registry, grouped, with a live trace per series.
 *
 * The screen is split into two halves that never mix: series that produced a value, and series
 * that did not — the latter rendered from `MetricState` with its reason, so a phone that refuses
 * to show system CPU looks *different* from a phone where the CPU is idle. The desktop's 17
 * screens collapse here into one grouped list because a phone has one column, not three.
 */
@Composable
fun MetricsScreen(viewModel: MonitorViewModel, open: (Destination) -> Unit) {
    val snapshot by viewModel.snapshot.collectAsState()
    val capabilities by viewModel.capabilities.collectAsState()

    val live = remember(snapshot.atMs) {
        snapshot.readings.values.filter { it.value != null }
    }
    val missing = remember(snapshot.atMs) {
        snapshot.readings.values.filter { it.value == null }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Metrics",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "${live.size} of ${live.size + missing.size} series reporting on this device",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        MetricGroup.entries.forEach { group ->
            val rows = live.filter { MetricRegistry.defOrNull(it.series)?.group == group }
            if (rows.isEmpty()) return@forEach
            GlassCard {
                SectionLabel(group.title)
                Spacer(Modifier.height(8.dp))
                rows.forEach { reading ->
                    SeriesRow(reading, viewModel)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }

        val deniedGroups = missing.groupBy { MetricRegistry.defOrNull(it.series)?.group ?: MetricGroup.SYSTEM }
        if (deniedGroups.isNotEmpty()) {
            GlassCard(corner = 16.dp) {
                SectionLabel("Not available here")
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Android hides these from a normal app. Each one says why.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                deniedGroups.forEach { (group, rows) ->
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    rows.sortedBy { it.series }.forEach { reading ->
                        MissingRow(reading)
                    }
                }
            }
        }

        if (capabilities.isNotEmpty()) {
            GlassCard(corner = 16.dp) {
                SectionLabel("Data coverage")
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "What each source actually returned on this phone. A blocked source is " +
                        "shown as a gap with its reason — never as a zero.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                CoverageLegend()
                Spacer(Modifier.height(12.dp))
                capabilities.forEach { cap ->
                    CapabilityChip(cap)
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        dev.pulse.android.ui.components.LinkCard(
            "Hardware",
            "The static spec sheet behind these numbers",
            Modifier.fillMaxWidth()
        ) { open(Destination.Hardware) }
    }
}

@Composable
private fun SeriesRow(reading: Reading, viewModel: MonitorViewModel) {
    val def = MetricRegistry.defOrNull(reading.series)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = def?.label ?: reading.series,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = reading.series +
                    if (reading.provenance == Provenance.ESTIMATED) " · estimated" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = Format.auto(
                    reading.value ?: Double.NaN,
                    def?.unit ?: MetricUnit.COUNT,
                    def?.precision ?: 1
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = when (reading.state) {
                    is MetricState.Stale -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            if (reading.state is MetricState.Stale) {
                Text(
                    text = "stale",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFF2B45C)
                )
            }
        }
    }
    if (reading.value != null) {
        Spacer(Modifier.height(6.dp))
        Sparkline(
            values = viewModel.chartSeries(reading.series, points = 80),
            modifier = Modifier.fillMaxWidth().height(36.dp),
            line = colorOf(reading.series),
            includeZero = def?.unit == MetricUnit.PERCENT
        )
    }
}

@Composable
private fun MissingRow(reading: Reading) {
    val reason = reading.state.reasonOrNull ?: "Not reported on this device"
    Column(modifier = Modifier.padding(top = 6.dp)) {
        Text(
            text = MetricRegistry.defOrNull(reading.series)?.label ?: reading.series,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFF87474).copy(alpha = 0.85f)
        )
    }
}

private fun colorOf(series: String): Color = when {
    series.startsWith("mem.") -> Color(0xFFA88CFA)
    series.startsWith("net.") -> Color(0xFF40C896)
    series.startsWith("power.") -> Color(0xFFF2B45C)
    series.startsWith("thermal.") || series.contains("temp") -> Color(0xFFF87474)
    else -> Color(0xFF56C8FC)
}

/**
 * The four coverage states, spelled out once so the dots in the list are not a private code.
 * The order matches severity: measured here → needs the optional shell tier → blocked by the
 * platform → this device has no such sensor.
 */
@Composable
private fun CoverageLegend() {
    val entries = listOf(
        Color(0xFF40C896) to "measured here",
        Color(0xFFA88CFA) to "needs Shizuku",
        Color(0xFFF87474) to "blocked by Android",
        Color(0xFF8A96A6) to "not on this device"
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { (tint, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(tint)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
