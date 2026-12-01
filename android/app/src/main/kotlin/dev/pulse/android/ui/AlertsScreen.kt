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
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.core.alerts.Severity
import dev.pulse.core.alerts.defaultAlertRules
import dev.pulse.core.alerts.AlertEvent
import dev.pulse.core.metrics.MetricRegistry
import dev.pulse.core.model.Format
import dev.pulse.core.model.Unit as MetricUnit

/**
 * Alerts: the shared rule set, its current state, and its history.
 *
 * The same five rules the desktop and the TUI fire on, read from `defaultAlertRules()`, so a
 * threshold can never drift between the three front-ends. Hysteresis lives in `AlertEngine`
 * (fire after `forSec`, clear after `clearSec`); this screen only reports what the engine says,
 * including an active event's peak and current value.
 */
@Composable
fun AlertsScreen(viewModel: MonitorViewModel) {
    val events by viewModel.alerts.collectAsState()
    val snapshot by viewModel.snapshot.collectAsState()

    val active = events.filter { it.active }
    val past = events.filter { !it.active }
    val rules = defaultAlertRules()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Alerts",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "The same rules the desktop app and the TUI use. Each must hold for its own window before it fires, so a value hovering on the line does not notify you every two seconds.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        GlassCard {
            SectionLabel("Rules")
            Spacer(Modifier.height(8.dp))
            rules.forEach { rule ->
                val value = snapshot.value(rule.seriesKey)
                val unit = MetricRegistry.defOrNull(rule.seriesKey)?.unit ?: MetricUnit.COUNT
                val tripped = value != null && when (rule.comparator) {
                    dev.pulse.core.alerts.Comparator.GT -> value > rule.threshold
                    dev.pulse.core.alerts.Comparator.LT -> value < rule.threshold
                    dev.pulse.core.alerts.Comparator.OUTSIDE ->
                        value < rule.threshold || value > (rule.clearThreshold ?: rule.threshold)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = rule.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (tripped) severityColor(rule.severity)
                            else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${rule.forSec}s to fire · ${rule.clearSec}s to clear · ${rule.severity.name.lowercase()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = value?.let { Format.auto(it, unit, 1) } ?: "—",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (tripped) severityColor(rule.severity)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (active.isNotEmpty()) {
            GlassCard(corner = 16.dp) {
                SectionLabel("Active")
                Spacer(Modifier.height(8.dp))
                active.forEach { event ->
                    AlertRow(event, viewModel)
                    Spacer(Modifier.height(10.dp))
                }
            }
        }

        GlassCard(corner = 16.dp) {
            SectionLabel("Recent")
            Spacer(Modifier.height(8.dp))
            if (past.isEmpty()) {
                Text(
                    text = "Nothing has fired yet on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                past.take(20).forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = event.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = timeLabel(event.firedAtMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlertRow(event: AlertEvent, viewModel: MonitorViewModel) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = event.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = severityColor(event.severity)
            )
            Text(
                text = "since ${timeLabel(event.firedAtMs)} · peak ${Format.auto(event.peak, unitOfEvent(event.ruleId), 1)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (event.acknowledged) {
            Text(
                text = "Acknowledged",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x14FFFFFF))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        } else {
            Text(
                text = "Acknowledge",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFF56C8FC),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x2E56C8FC))
                    .clickable { viewModel.acknowledge(event.ruleId) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

private fun unitOfEvent(ruleId: Long): MetricUnit =
    defaultAlertRules().firstOrNull { it.id == ruleId }
        ?.let { MetricRegistry.defOrNull(it.seriesKey)?.unit } ?: MetricUnit.PERCENT

private fun severityColor(severity: Severity): Color = when (severity) {
    Severity.INFO -> Color(0xFF40C896)
    Severity.WARN -> Color(0xFFF2B45C)
    Severity.CRITICAL -> Color(0xFFF87474)
}

private fun timeLabel(atMs: Long): String {
    val delta = (System.currentTimeMillis() - atMs) / 1000.0
    return if (delta < 60) "just now" else Format.duration(delta)
}
