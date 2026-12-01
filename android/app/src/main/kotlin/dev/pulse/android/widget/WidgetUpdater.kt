package dev.pulse.android.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import dev.pulse.core.model.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Bridge between the sampler and the home-screen widget.
 *
 * Android's `updatePeriodMillis` has a hard 30-minute floor — the platform ignores anything
 * shorter (documented in `res/xml/pulse_widget_info.xml`), so no amount of configuration can make
 * a widget polled by the system look real-time. Pulse therefore pushes the widget from the
 * sampler itself while monitoring runs (every 5 s, alongside the notification refresh), and keeps
 * a persisted "as of" record so the platform's own 30-minute refresh renders a *labelled* stale
 * value instead of an unlabelled one that reads as live.
 */
object WidgetUpdater {

    /** Values the widget renders. Null means "nothing has ever been sampled in this install". */
    data class WidgetData(
        val atMs: Long,
        val cpuPct: Double?,
        val memUsedBytes: Double?,
        val memTotalBytes: Double?,
        val batteryPct: Double?,
        val live: Boolean
    )

    @Volatile
    var latest: WidgetData? = null
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    const val KEY_AT = "widget.at_ms"
    const val KEY_CPU = "widget.cpu_pct"
    const val KEY_MEM_USED = "widget.mem_used"
    const val KEY_MEM_TOTAL = "widget.mem_total"
    const val KEY_BATT = "widget.batt_pct"
    const val KEY_LIVE = "widget.live"

    fun push(context: Context, snapshot: Snapshot, paused: Boolean) {
        val data = WidgetData(
            // The widget's timestamp is *when the sample was taken*, not when this call ran: the
            // "as of" label exists to tell the truth about staleness, and stamping it with now()
            // would age a delayed or replayed snapshot into looking fresh.
            atMs = snapshot.atMs,
            cpuPct = snapshot.value("cpu.total.pct"),
            memUsedBytes = snapshot.value("mem.used.bytes"),
            memTotalBytes = snapshot.value("mem.total.bytes"),
            batteryPct = snapshot.value("power.battery.pct"),
            live = !paused
        )
        latest = data
        persist(context, data)
        requestUpdate(context)
    }

    fun pushStopped(context: Context) {
        val previous = latest ?: return
        val stopped = previous.copy(live = false)
        latest = stopped
        persist(context, stopped)
        requestUpdate(context)
    }

    private fun persist(context: Context, data: WidgetData) {
        runCatching {
            val store = dev.pulse.android.PulseMonitor.get(context).store
            store.putSetting(KEY_AT, data.atMs.toString())
            store.putSetting(KEY_CPU, data.cpuPct?.toString() ?: "")
            store.putSetting(KEY_MEM_USED, data.memUsedBytes?.toString() ?: "")
            store.putSetting(KEY_MEM_TOTAL, data.memTotalBytes?.toString() ?: "")
            store.putSetting(KEY_BATT, data.batteryPct?.toString() ?: "")
            store.putSetting(KEY_LIVE, if (data.live) "1" else "0")
        }
    }

    /** Read what was last persisted, for the case where the process has since been killed. */
    fun restore(context: Context): WidgetData? {
        latest?.let { return it }
        return runCatching {
            val store = dev.pulse.android.PulseMonitor.get(context).store
            val at = store.getSetting(KEY_AT, null)?.toLongOrNull() ?: return null
            WidgetData(
                atMs = at,
                cpuPct = store.getSetting(KEY_CPU, null)?.toDoubleOrNull(),
                memUsedBytes = store.getSetting(KEY_MEM_USED, null)?.toDoubleOrNull(),
                memTotalBytes = store.getSetting(KEY_MEM_TOTAL, null)?.toDoubleOrNull(),
                batteryPct = store.getSetting(KEY_BATT, null)?.toDoubleOrNull(),
                live = store.getSetting(KEY_LIVE, "0") == "1"
            )
        }.getOrNull()
    }

    private fun requestUpdate(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { PulseWidget().updateAll(appContext) }
        }
    }
}
