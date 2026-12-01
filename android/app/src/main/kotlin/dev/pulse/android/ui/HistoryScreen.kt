package dev.pulse.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.MonitorViewModel
import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Format
import dev.pulse.core.model.Unit as MetricUnit
import dev.pulse.android.ui.components.EmptyChart
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.android.ui.components.Sparkline
import dev.pulse.core.model.MetricGroup

/**
 * History: the persisted retention pyramid (10 s / 24 h → 60 s / 7 d → 900 s / 90 d), read back
 * out of the on-device SQLite store.
 *
 * This is the screen that proves history survives a restart: values here come from disk, not from
 * the in-memory ring, so closing and reopening the app leaves the curve where it was. The range
 * picker moves *both* endpoints through `Store.bestResolution`, which is the same function the
 * desktop app uses, so the two builds pick identical granularities for identical spans.
 */
@Composable
fun HistoryScreen(viewModel: MonitorViewModel) {
    val history by viewModel.history.collectAsState()
    val stats by viewModel.storeStats.collectAsState()
    val snapshot by viewModel.snapshot.collectAsState()

    var rangeHours by remember { mutableStateOf(24) }
    var series by remember { mutableStateOf("cpu.total.pct") }

    val nowSec = System.currentTimeMillis() / 1000
    val fromSec = nowSec - rangeHours * 3600L

    LaunchedEffect(rangeHours, series, snapshot.atMs / 60_000) {
        viewModel.loadHistory(series, fromSec, nowSec)
    }

    val def = MetricRegistry.defOrNull(series)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "History",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        // ------------------------------------------------------------------ range
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x14FFFFFF))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(1, 6, 24, 168, 720).forEach { hours ->
                RangeChip(
                    label = rangeLabel(hours),
                    selected = hours == rangeHours,
                    onClick = { rangeHours = hours }
                )
            }
        }

        // ------------------------------------------------------------------ series picker
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricGroup.entries.forEach { group ->
                MetricRegistry.byGroup(group)
                    .filter { it.unit != MetricUnit.TEXT && it.kind != dev.pulse.core.model.SeriesKind.ENUM }
                    .filter { it.retention != dev.pulse.core.model.Retention.NONE }
                    .take(2)
                    .forEach { metric ->
                        SeriesChip(
                            label = metric.label,
                            selected = metric.id == series,
                            onClick = { series = metric.id }
                        )
                    }
            }
        }

        // ------------------------------------------------------------------ chart
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionLabel(def?.label ?: series)
                Text(
                    text = "last ${rangeLabel(rangeHours)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))

            if (history.isEmpty()) {
                EmptyChart(Modifier.fillMaxWidth().height(140.dp))
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Nothing recorded in this window yet. Values are written to the on-device store every 2 s while monitoring runs, and are read back from disk after a restart.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Sparkline(
                    values = history.map { it.avg },
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    includeZero = def?.unit == MetricUnit.PERCENT
                )
                Spacer(Modifier.height(10.dp))
                val points = history.map { it.avg }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Stat("Min", Format.auto(points.min(), def?.unit ?: MetricUnit.COUNT, def?.precision ?: 1))
                    Stat("Avg", Format.auto(points.average(), def?.unit ?: MetricUnit.COUNT, def?.precision ?: 1))
                    Stat("Max", Format.auto(points.max(), def?.unit ?: MetricUnit.COUNT, def?.precision ?: 1))
                    Stat("Points", history.size.toString())
                }
            }
        }

        // ------------------------------------------------------------------ store
        GlassCard(corner = 16.dp) {
            SectionLabel("On-device store")
            Spacer(Modifier.height(8.dp))
            Stat("Chunks", Format.count(stats.chunks.toDouble()))
            Stat("Series", Format.count(stats.series.toDouble()))
            Stat("Size on disk", Format.bytes(stats.bytes.toDouble()))
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Retention pyramid: 10 s for 24 h, 60 s for 7 d, 900 s for 90 d. Older points are pruned hourly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun RangeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) Color(0xFF04202C) else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color(0xFF56C8FC) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun SeriesChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) Color(0xFF56C8FC) else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) Color(0x2E56C8FC) else Color(0x10FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

private fun rangeLabel(hours: Int): String = when (hours) {
    1 -> "1 h"
    6 -> "6 h"
    24 -> "24 h"
    168 -> "7 d"
    720 -> "30 d"
    else -> "$hours h"
}
