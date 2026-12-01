package dev.pulse.android.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.pulse.core.model.Format
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The home-screen widget.
 *
 * It renders exactly three numbers — CPU, memory, battery — because that is what fits legibly in
 * a 3×2 cell, and it stamps an explicit "as of <time>" whenever the values are not being pushed
 * live right now. The distinction matters: a widget showing a stale number without a timestamp is
 * a widget lying to the user, and the platform's own 30-minute refresh floor guarantees that
 * staleness will happen eventually, not only when the service stops.
 */
class PulseWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = WidgetUpdater.latest ?: WidgetUpdater.restore(context)
        provideContent { Content(data) }
    }

    @Composable
    private fun Content(data: WidgetUpdater.WidgetData?) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Color(0xFF10131B)))
                .padding(12.dp)
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = "Pulse",
                    style = TextStyle(
                        color = ColorProvider(Color(0xFF56C8FC)),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                )
                Spacer(GlanceModifier.defaultWeight())
                val stamp = when {
                    data == null -> "no data"
                    data.live -> "Live"
                    else -> "As of " + timeLabel(data.atMs)
                }
                Text(
                    text = stamp,
                    style = TextStyle(
                        color = ColorProvider(
                            if (data?.live == true) Color(0xFF40C896) else Color(0xFF8A96A6)
                        ),
                        fontSize = 10.sp
                    )
                )
            }

            Spacer(GlanceModifier.height(6.dp))

            if (data == null) {
                Text(
                    text = "Open Pulse and start monitoring to see values here.",
                    style = TextStyle(color = ColorProvider(Color(0xFF8A96A6)), fontSize = 11.sp)
                )
            } else {
                MetricRow("CPU", data.cpuPct?.let { Format.percent(it, 0) })
                MetricRow(
                    "Memory",
                    if (data.memUsedBytes != null && data.memTotalBytes != null)
                        "${Format.bytes(data.memUsedBytes)} / ${Format.bytes(data.memTotalBytes)}"
                    else null
                )
                MetricRow("Battery", data.batteryPct?.let { Format.percent(it, 0) })
            }
        }
    }

    @Composable
    private fun MetricRow(label: String, value: String?) {
        Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(
                text = label,
                style = TextStyle(color = ColorProvider(Color(0xFF8A96A6)), fontSize = 11.sp)
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = value ?: "—",
                style = TextStyle(
                    color = ColorProvider(Color(0xFFE6EAF0)),
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp
                )
            )
        }
    }
}

/**
 * The broadcast receiver Android drives the widget lifecycle through. It accepts only
 * `APPWIDGET_UPDATE` (the only action in the manifest filter) and does no IPC of its own.
 */
class PulseWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PulseWidget()
}

private fun timeLabel(atMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(atMs))
