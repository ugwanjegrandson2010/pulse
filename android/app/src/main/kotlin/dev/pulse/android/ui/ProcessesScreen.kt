package dev.pulse.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.nav.Destination
import dev.pulse.android.probe.CapState
import dev.pulse.android.ui.components.CapabilityChip
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.LinkCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.android.ui.components.TagPill
import dev.pulse.core.model.Format
import dev.pulse.core.model.ProcessSample

/**
 * The process screen, T0.
 *
 * Android's sandbox means `getRunningAppProcesses()` returns this app's own processes and
 * nothing else, and `/proc/<pid>` for other users is closed to a normal app (pulse-10 §2). The
 * screen therefore shows exactly one real row — this app, read from `/proc/self/stat` — and
 * states the limitation in the spec's own words with the Shizuku unlock path beneath it. A list
 * that silently shows one process as if it were the machine would be the single worst thing this
 * app could ship.
 */
@Composable
fun ProcessesScreen(viewModel: MonitorViewModel, open: (Destination) -> Unit) {
    val snapshot by viewModel.snapshot.collectAsState()
    val capabilities by viewModel.capabilities.collectAsState()

    val elevated = capabilities.firstOrNull { it.label == "All processes" }
    val elevatedOK = elevated?.state == CapState.OK

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Apps",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (!elevatedOK) {
            GlassCard(corner = 16.dp) {
                SectionLabel("Why you can only see one app")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = dev.pulse.android.probe.Capabilities.shizukuUnlock,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TagPill("T0 · no elevated tier", tint = Color(0xFFF2B45C))
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Grant Shizuku and the whole table appears in one refresh — no root, no reboot, revoked from the Shizuku app at any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            GlassCard(corner = 16.dp) {
                SectionLabel("Elevated view")
                Spacer(Modifier.height(6.dp))
                elevated?.let { CapabilityChip(it) }
            }
        }

        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionLabel("Processes")
                Text(
                    text = "${snapshot.processes.size} visible",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))

            if (snapshot.processes.isEmpty()) {
                Text(
                    text = "No process row yet — the first sample of /proc/self/stat is pending.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                HeaderRow()
                snapshot.processes.forEach { process ->
                    ProcessRow(process)
                }
            }
        }

        val selfCap = capabilities.firstOrNull { it.label == "Own process" }
        if (selfCap != null && selfCap.state != CapState.OK) {
            GlassCard(corner = 16.dp) { CapabilityChip(selfCap) }
        }

        LinkCard(
            "Hardware",
            "See what this device is running on",
            Modifier.fillMaxWidth()
        ) { open(Destination.Hardware) }
    }
}

@Composable
private fun HeaderRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        HeaderCell("Process", 1f)
        HeaderCell("CPU", 0.5f, end = true)
        HeaderCell("Memory", 0.7f, end = true)
    }
}

/**
 * One column header, weighted like the row it heads.
 *
 * Scoped to [RowScope] for the same reason as [HeaderRow]'s cells: `Modifier.weight` only exists
 * inside the row, so the weights in the header and the body of the table are checked against each
 * other by the compiler rather than by eye.
 */
@Composable
private fun RowScope.HeaderCell(text: String, weight: Float, end: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(weight),
        textAlign = if (end) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Start
    )
}

@Composable
private fun ProcessRow(process: ProcessSample) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = process.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            Text(
                text = "pid ${process.pid} · ${process.state.name.lowercase()} · ${process.threads} threads",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        Text(
            text = "${"%.1f".format(process.cpuPct)} %",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF56C8FC),
            modifier = Modifier.weight(0.5f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End
        )
        Text(
            text = Format.bytes(process.rssBytes.toDouble()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.7f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End
        )
    }
}
