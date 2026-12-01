package dev.pulse.android.monitor

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import dev.pulse.android.Notifications
import dev.pulse.android.PulseMonitor
import dev.pulse.android.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The foreground service that keeps sampling alive while the app is closed.
 *
 * What it is, precisely: a second *lease* on the shared [PulseMonitor]. The sampler belongs to
 * the monitor, not to this service, so the service never starts a loop of its own — it tells the
 * monitor somebody still needs it, refreshes the notification that proves it, and releases on the
 * way out. That is why leaving the app does not restart sampling and why force-stopping either
 * side cannot strand a background loop.
 *
 * Type: `specialUse` (API 34+), because continuous on-device measurement is not any of the
 * enumerated types. The subtype declaration is in the manifest, where Google asks for it.
 */
class MonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var leaseJob: Job? = null
    private var ticker: Job? = null

    @Volatile
    private var paused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> paused = true
            ACTION_RESUME -> paused = false
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> { /* ACTION_START or a system redelivery */ }
        }

        // Promote to foreground first: on API 34+ the window between startForeground and the
        // first tick is the one that produces "Context.startForegroundService() did not then
        // call Service.startForeground()" crashes.
        promote()

        if (leaseJob == null) {
            leaseJob = serviceScope.launch {
                runCatching { PulseMonitor.get(this@MonitorService).acquire() }
            }
        }

        startTicker()
        return START_STICKY
    }

    private fun promote() {
        val notification = Notifications.monitorNotification(this, paused)
        // FOREGROUND_SERVICE_TYPE_SPECIAL_USE only exists on API 34+. Below that there is no
        // type system to satisfy, and 0 means "no specific type" — which is what pre-34 devices
        // expect and the only value that does not throw.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ID_MONITOR, notification, type)
        } catch (e: SecurityException) {
            // The user revoked POST_NOTIFICATIONS (or the platform refused the type). Sampling
            // must continue — the settings screen carries the copy explaining that it is now
            // invisible — and the crash must not take the process with it.
            runCatching { startForeground(Notifications.ID_MONITOR, notification) }
        }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = serviceScope.launch {
            val monitor = PulseMonitor.get(this@MonitorService)
            var lastAlertCount = 0
            while (isActive) {
                val snap = monitor.snapshot.value
                val active = monitor.alertEvents.value.count { it.active }
                if (!paused) {
                    Notifications.post(
                        this@MonitorService,
                        Notifications.ID_MONITOR,
                        Notifications.monitorNotification(this@MonitorService, false)
                    )
                }
                if (active > lastAlertCount) {
                    val event = monitor.alertEvents.value.firstOrNull { it.active }
                    if (event != null) {
                        Notifications.post(
                            this@MonitorService,
                            Notifications.ID_ALERT,
                            Notifications.alertNotification(
                                this@MonitorService,
                                event.label,
                                "Peak ${"%.1f".format(event.peak)}"
                            )
                        )
                    }
                }
                lastAlertCount = active
                WidgetUpdater.push(this@MonitorService, snap, paused)
                delay(5_000L)
            }
        }
    }

    override fun onDestroy() {
        ticker?.cancel()
        ticker = null
        val job = leaseJob
        leaseJob = null
        serviceScope.launch {
            runCatching { PulseMonitor.get(this@MonitorService).release() }
            job?.cancel()
        }
        WidgetUpdater.pushStopped(this)
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away must not stop monitoring if the switch is on: that is the entire
        // point of the service. Sampling continues; nothing here stops it.
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        const val ACTION_START = "dev.pulse.android.monitor.START"
        const val ACTION_PAUSE = "dev.pulse.android.monitor.PAUSE"
        const val ACTION_RESUME = "dev.pulse.android.monitor.RESUME"
        const val ACTION_STOP = "dev.pulse.android.monitor.STOP"

        fun start(context: Context) {
            val intent = Intent(context, MonitorService::class.java).setAction(ACTION_START)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MonitorService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun pause(context: Context) =
            runCatching { context.startService(Intent(context, MonitorService::class.java).setAction(ACTION_PAUSE)) }

        fun resume(context: Context) =
            runCatching { context.startService(Intent(context, MonitorService::class.java).setAction(ACTION_RESUME)) }
    }
}
