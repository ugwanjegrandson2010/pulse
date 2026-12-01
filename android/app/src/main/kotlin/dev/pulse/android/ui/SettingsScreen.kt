package dev.pulse.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pulse.android.monitor.MonitorService
import dev.pulse.android.MonitorViewModel
import dev.pulse.android.SettingsRepository
import dev.pulse.android.nav.Destination
import dev.pulse.android.ui.components.GlassCard
import dev.pulse.android.ui.components.LinkCard
import dev.pulse.android.ui.components.SectionLabel
import dev.pulse.core.model.Format

/**
 * Settings: what monitoring does when you are not looking, and the three permission sentences the
 * spec requires verbatim (pulse-10 §9).
 *
 * The service is controlled from here rather than implicitly, so "monitor in the background" is a
 * switch the user can see and turn off — the notification exists to make the same fact visible in
 * the shade, not to be the only way to learn about it.
 */
@Composable
fun SettingsScreen(viewModel: MonitorViewModel, open: (Destination) -> Unit) {
    val context = LocalContext.current
    val settings by viewModel.appSettings.collectAsState()
    val running by viewModel.running.collectAsState()
    val storeStats by viewModel.storeStats.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        // ---------------------------------------------------------------- monitoring
        GlassCard {
            SectionLabel("Monitoring")
            Spacer(Modifier.height(10.dp))

            ToggleRow(
                title = "Monitor while closed",
                subtitle = if (running) "Sampling now · every ${settings.intervalSec} s"
                else "Paused — nothing is being read",
                checked = settings.monitorWhenClosed,
                onCheckedChange = { enabled ->
                    viewModel.settings.setMonitorWhenClosed(enabled)
                    if (enabled) MonitorService.start(context) else MonitorService.stop(context)
                }
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Sampling runs in a foreground service so Android does not kill it. Its notification is how you can always see that it is on.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(14.dp))
            ToggleRow(
                title = "Show top apps on Overview",
                subtitle = "Uses this app's own process row; other apps need the elevated tier",
                checked = settings.showTopApps,
                onCheckedChange = { viewModel.settings.setShowTopApps(it) }
            )
        }

        // ---------------------------------------------------------------- permissions
        GlassCard(corner = 16.dp) {
            SectionLabel("Permissions")
            Spacer(Modifier.height(10.dp))

            PermissionRow(
                title = "Notifications",
                copy = context.getString(dev.pulse.android.R.string.permission_notifications),
                actionLabel = "Open notification settings",
                onClick = { openNotificationSettings(context) }
            )
            PermissionRow(
                title = "Usage access",
                copy = context.getString(dev.pulse.android.R.string.permission_usage_access),
                actionLabel = "Open usage access",
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            PermissionRow(
                title = "Shizuku",
                copy = context.getString(dev.pulse.android.R.string.permission_shizuku),
                actionLabel = "Open Shizuku",
                onClick = { openShizuku(context) }
            )
        }

        // ---------------------------------------------------------------- storage
        GlassCard(corner = 16.dp) {
            SectionLabel("History storage")
            Spacer(Modifier.height(8.dp))
            StoreLine("Chunks", Format.count(storeStats.chunks.toDouble()))
            StoreLine("Series", Format.count(storeStats.series.toDouble()))
            StoreLine("Size on disk", Format.bytes(storeStats.bytes.toDouble()))
            StoreLine("Database", "private · ${Build.MODEL ?: "device"}")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "All history stays on this device. The `local` build has no network permission at all, so it cannot send anything anywhere.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---------------------------------------------------------------- secondary screens
        LinkCard("Alerts", "Rules, active events and history", Modifier.fillMaxWidth()) {
            open(Destination.Alerts)
        }
        LinkCard("Hardware", "The full spec sheet", Modifier.fillMaxWidth()) {
            open(Destination.Hardware)
        }
        LinkCard("Data coverage", "What each source returned and why", Modifier.fillMaxWidth()) {
            open(Destination.Metrics)
        }

        // ---------------------------------------------------------------- about
        GlassCard(corner = 16.dp) {
            SectionLabel("About")
            Spacer(Modifier.height(6.dp))
            StoreLine("Version", versionName(context))
            StoreLine("Package", context.packageName)
            StoreLine("ABI", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            StoreLine("Android", "API ${Build.VERSION.SDK_INT} (min 26)")
        }
    }
}

private fun versionName(context: Context): String =
    runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "—"
    }.getOrDefault("—")

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.padding(start = 10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Color(0xFF56C8FC),
                checkedThumbColor = Color(0xFF04202C),
                checkedBorderColor = Color(0xFF56C8FC)
            )
        )
    }
}

@Composable
private fun PermissionRow(title: String, copy: String, actionLabel: String, onClick: () -> Unit) {
    Column(modifier = Modifier.padding(bottom = 12.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = copy,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.labelMedium,
            color = Color(0xFF56C8FC),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x2E56C8FC))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun StoreLine(label: String, value: String) {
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

private fun openNotificationSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null))
    }
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openShizuku(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
    if (intent != null) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    } else {
        runCatching {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://shizuku.rikka.app/")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
