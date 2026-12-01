package dev.pulse.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.android.ui.components.TagPill
import dev.pulse.core.model.Format
import dev.pulse.core.model.Provenance
import dev.pulse.core.model.SystemSpec

/**
 * Hardware: the spec sheet Android will actually give us.
 *
 * Every row carries its provenance chip, because on a phone most of what people want to know
 * ("what SoC is this?") is *reported* by the OS rather than read from hardware, and the few rows
 * we do derive are labelled as such. The note under each section repeats what the platform does
 * not expose instead of leaving a blank that looks like an omission.
 */
@Composable
fun HardwareScreen(viewModel: MonitorViewModel) {
    val spec by viewModel.spec.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Hardware",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        val current = spec
        if (current == null) {
            GlassCard(corner = 16.dp) {
                Text(
                    text = "The inventory is collected during the first sample. It appears here within a second of monitoring starting.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(
                text = "${current.hostname} · collected ${Format.duration((System.currentTimeMillis() - current.collectedAtMs) / 1000.0)} ago",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SpecBody(current)
        }
    }
}

@Composable
private fun SpecBody(spec: SystemSpec) {
    spec.sections.forEach { section ->
        GlassCard {
            SectionLabel(section.title)
            Spacer(Modifier.height(8.dp))
            section.rows.forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier.weight(1.2f),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = row.value,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End
                        )
                    }
                    if (row.provenance != Provenance.REPORTED || row.sensitive) {
                        Spacer(Modifier.padding(start = 6.dp))
                        TagPill(
                            text = if (row.sensitive) "sensitive" else row.provenance.short,
                            tint = provenanceColor(row.provenance)
                        )
                    }
                }
            }
            if (section.note != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = section.note!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF8A96A6)
                )
            }
        }
    }
}

private fun provenanceColor(provenance: Provenance): Color = when (provenance) {
    Provenance.MEASURED -> Color(0xFF40C896)
    Provenance.DERIVED -> Color(0xFF56C8FC)
    Provenance.ESTIMATED -> Color(0xFFF2B45C)
    Provenance.REPORTED -> Color(0xFFA88CFA)
}
