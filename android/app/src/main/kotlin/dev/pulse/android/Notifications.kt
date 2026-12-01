package dev.pulse.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.pulse.android.monitor.MonitorService

/**
 * Notification plumbing for the monitoring service.
 *
 * Two channels, because the user must be able to silence alerts without silencing the fact that
 * monitoring is running — the two things a person wants to control independently (pulse-10 §4).
 *
 * Permission handling is honest: on API 33+ `POST_NOTIFICATIONS` is a runtime permission and the
 * service may be started without it. Android will then run the service with no visible
 * notification, which is exactly what the spec's own copy warns about, so Settings surfaces that
 * sentence rather than pretending the notification is optional and harmless.
 */
object Notifications {

    const val CHANNEL_MONITOR = "pulse.monitor"
    const val CHANNEL_ALERTS = "pulse.alerts"

    const val ID_MONITOR = 1001
    const val ID_ALERT = 1002

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val monitor = NotificationChannel(
            CHANNEL_MONITOR,
            context.getString(R.string.notification_channel_monitor),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notification_channel_monitor_desc)
            setShowBadge(false)
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            context.getString(R.string.notification_channel_alerts),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.notification_channel_alerts_desc)
        }
        manager.createNotificationChannel(monitor)
        manager.createNotificationChannel(alerts)
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** The ongoing notification that keeps the sampler alive while the app is closed. */
    fun monitorNotification(context: Context, paused: Boolean): Notification {
        ensureChannels(context)

        val openIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (paused) {
            NotificationCompat.Action(
                R.drawable.ic_stat_pulse,
                context.getString(R.string.notification_action_resume),
                serviceIntent(context, MonitorService.ACTION_RESUME)
            )
        } else {
            NotificationCompat.Action(
                R.drawable.ic_stat_pulse,
                context.getString(R.string.notification_action_pause),
                serviceIntent(context, MonitorService.ACTION_PAUSE)
            )
        }

        return NotificationCompat.Builder(context, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_pulse)
            .setContentTitle(
                if (paused) context.getString(R.string.notification_paused)
                else context.getString(R.string.notification_title)
            )
            .setContentText(
                if (paused) "Tap Resume to start sampling again"
                else context.getString(R.string.notification_text)
            )
            .setContentIntent(openIntent)
            .setOngoing(!paused)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(toggleAction)
            .addAction(
                NotificationCompat.Action(
                    null,
                    context.getString(R.string.notification_action_open),
                    openIntent
                )
            )
            .build()
    }

    /** A threshold alert, on its own channel, independent of the service notification. */
    fun alertNotification(context: Context, title: String, text: String): Notification {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_pulse)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()
    }

    fun post(context: Context, id: Int, notification: Notification) {
        if (!canPost(context)) return
        NotificationManagerCompat.from(context).notify(id, notification)
    }

    fun cancel(context: Context, id: Int) {
        NotificationManagerCompat.from(context).cancel(id)
    }

    private fun serviceIntent(context: Context, action: String): PendingIntent =
        PendingIntent.getService(
            context,
            action.hashCode(),
            Intent(context, MonitorService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
