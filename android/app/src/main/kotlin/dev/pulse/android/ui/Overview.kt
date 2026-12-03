package dev.pulse.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.nav.Destination
import dev.pulse.android.ui.components.CapabilityChip
import dev.pulse.android.ui.components.IconKind
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.LinkCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.android.ui.components.Sparkline
import dev.pulse.android.ui.components.StatTile
import dev.pulse.android.ui.components.TagPill
import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Format
import dev.pulse.core.model.MetricState
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Unit as MetricUnit

/**
 * Overview: the four numbers a person opens this app for, plus the honest state of the source
 * behind each of them.
 *
 * Every tile is [StatTile], which renders `—` plus a reason when a series is unavailable rather
 * than a plausible-looking zero, and the two most-likely-to-be-denied sources (system CPU, the
 * process list) surface their unlock path here instead of hiding it in a settings screen.
 */
@Composable
fun Overview(viewModel: MonitorViewModel, open: (Destination) -> Unit) {
    val snapshot by viewModel.snapshot.collectAsState()
    val running by viewModel.running.collectAsState()
    val capabilities by viewModel.capabilities.collectAsState()
    val settings by viewModel.appSettings.collectAsState()
    val alerts by viewModel.alerts.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {

        // ------------------------------------------------------------------ status line
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = snapshot.hostname.ifBlank { "This device" },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = snapshot.platform.ifBlank { "waiting for the first sample" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(if (running) Color(0xFF40C896) else Color(0xFF8A96A6))
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (running) "Live · 2 s" else "Paused",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (running) Color(0xFF40C896) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (alerts.any { it.active }) {
            val active = alerts.first { it.active }
            GlassCard(corner = 14.dp) {
                Text(
                    text = "⚠ ${active.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF87474)
                )
                Text(
                    text = "Peak ${Format.auto(active.peak, unitForRule(active.ruleId), 1)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ------------------------------------------------------------------ hero: CPU
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionLabel("CPU")
                Text(
                    text = coreCountLabel(snapshot.reading("cpu.freq.max.mhz")),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))

            val cpu = snapshot.reading("cpu.total.pct")
            val cpuPct = cpu.value
            if (cpuPct != null) {
                Text(
                    text = Format.percent(cpuPct, 1),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                // Android 16's headroom-derived utilization is an estimate; saying so on the
                // hero card is the difference between a useful proxy and a fabricated number.
                if (cpu.provenance == Provenance.ESTIMATED) {
                    Spacer(Modifier.height(4.dp))
                    TagPill(cpu.provenance.label, tint = Color(0xFFF2B45C))
                }
            } else {
                Text(
                    text = "—",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = cpu.state.reasonOrNull ?: "Not reported on this device",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(10.dp))
            Sparkline(
                values = viewModel.chartSeries("cpu.total.pct"),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                line = Color(0xFF56C8FC)
            )

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                MiniStat("User", snapshot.reading("cpu.user.pct"))
                MiniStat("System", snapshot.reading("cpu.system.pct"))
                MiniStat("I/O wait", snapshot.reading("cpu.iowait.pct"))
                MiniStat("Temp", snapshot.reading("cpu.temp.pkg.c"))
            }
        }

        // ------------------------------------------------------------------ memory
        GlassCard {
            SectionLabel("Memory")
            Spacer(Modifier.height(8.dp))
            val used = snapshot.reading("mem.used.bytes")
            val total = snapshot.reading("mem.total.bytes")
            val pressure = snapshot.reading("mem.pressure.pct")
            // Locals first: `value` is a property of another module's class, so the compiler will
            // not smart-cast it — reading it into an immutable local is what makes the null check
            // propagate to its uses below.
            val usedBytes = used.value
            val totalBytes = total.value
            if (usedBytes != null && totalBytes != null) {
                Text(
                    text = "${Format.bytes(usedBytes)} of ${Format.bytes(totalBytes)}",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                Text(
                    text = "—",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = (used.state.reasonOrNull ?: total.state.reasonOrNull ?: "Not reported"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Sparkline(
                values = viewModel.chartSeries("mem.used.bytes"),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                line = Color(0xFFA88CFA)
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                MiniStat("Pressure", pressure)
                MiniStat("Cached", snapshot.reading("mem.cached.bytes"))
                MiniStat("Swap used", snapshot.reading("mem.swap.used.bytes"))
            }
        }

        // ------------------------------------------------------------------ 2×2 tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlassCard(modifier = Modifier.weight(1f), corner = 16.dp) {
                StatTile("Download", snapshot.reading("net.total.rx.rate"), icon = dev.pulse.android.ui.components.IconKind.Network)
            }
            GlassCard(modifier = Modifier.weight(1f), corner = 16.dp) {
                StatTile("Upload", snapshot.reading("net.total.tx.rate"), icon = dev.pulse.android.ui.components.IconKind.Network, accent = Color(0xFFA88CFA))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlassCard(modifier = Modifier.weight(1f), corner = 16.dp) {
                StatTile("Battery", snapshot.reading("power.battery.pct"), icon = dev.pulse.android.ui.components.IconKind.Battery, accent = Color(0xFF40C896))
            }
            GlassCard(modifier = Modifier.weight(1f), corner = 16.dp) {
                StatTile("Storage used", snapshot.reading("vol.root.used.pct"), icon = dev.pulse.android.ui.components.IconKind.Storage, accent = Color(0xFFF2B45C))
            }
        }

        // ------------------------------------------------------------------ thermal
        GlassCard {
            SectionLabel("Thermal")
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                MiniStat("CPU package", snapshot.reading("cpu.temp.pkg.c"), weight = 1f)
                MiniStat("Battery", snapshot.reading("power.battery.temp.c"), weight = 1f)
                MiniStat("Throttling", snapshot.reading("thermal.throttle.active"), weight = 1f)
            }
            Spacer(Modifier.height(6.dp))
            val zones = snapshot.readings.entries
                .filter { it.key.startsWith("thermal.zone.") && it.value.value != null }
                .sortedBy { it.key }
            if (zones.isNotEmpty()) {
                Text(
                    text = "${zones.size} sensor zones readable",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val cap = capabilities.firstOrNull { it.label == "Thermal zones" }
                if (cap != null) {
                    CapabilityChip(cap)
                }
            }
        }

        // ------------------------------------------------------------------ sources that say no
        val denied = capabilities.filter { it.label == "System CPU" || it.label == "All processes" }
        if (denied.isNotEmpty()) {
            GlassCard(corner = 16.dp) {
                SectionLabel("What this device won't tell us")
                Spacer(Modifier.height(8.dp))
                denied.forEach { cap ->
                    CapabilityChip(cap)
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        // ------------------------------------------------------------------ shortcuts
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LinkCard("Hardware", "Full spec sheet", Modifier.weight(1f)) { open(Destination.Hardware) }
            LinkCard(
                if (alerts.any { it.active }) "Alerts · ${alerts.count { it.active }} active" else "Alerts",
                "Rules and events",
                Modifier.weight(1f)
            ) { open(Destination.Alerts) }
        }
        LinkCard("Data coverage", "Every source, and why one is missing", Modifier.fillMaxWidth()) {
            open(Destination.Metrics)
        }
    }
}

/**
 * A labelled statistic inside a row of siblings.
 *
 * It is a `RowScope` member on purpose: `Modifier.weight` only exists inside a row, so the scope
 * *is* the contract that the caller is laying several of these out side by side — the compiler
 * enforces what the layout assumes.
 */
@Composable
private fun RowScope.MiniStat(label: String, reading: Reading?, weight: Float = 0f) {
    Column(modifier = if (weight > 0f) Modifier.weight(weight) else Modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = reading?.value?.let {
                Format.auto(it, MetricRegistry.defOrNull(reading.series)?.unit ?: MetricUnit.COUNT,
                    MetricRegistry.defOrNull(reading.series)?.precision ?: 1)
            } ?: "—",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (reading?.value == null) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}

private fun coreCountLabel(reading: Reading?): String =
    reading?.value?.let { "max ${Format.frequencyMhz(it)}" } ?: "core detail from sysfs"

private fun unitForRule(ruleId: Long): dev.pulse.core.model.Unit =
    dev.pulse.core.alerts.defaultAlertRules().firstOrNull { it.id == ruleId }
        ?.let { MetricRegistry.defOrNull(it.seriesKey)?.unit }
        ?: dev.pulse.core.model.Unit.PERCENT
