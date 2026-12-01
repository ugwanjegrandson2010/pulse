package dev.pulse.android

import android.content.Context
import dev.pulse.core.store.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App settings, stored through the shared `Store`'s key/value table so a backup bundle carries
 * them with the history instead of scattering preferences across two places.
 *
 * The flow is a plain in-memory mirror: the table is the source of truth, the flow exists so Compose
 * recomposes when a toggle moves.
 */
class SettingsRepository(private val store: Store) {

    data class Settings(
        /** Sampling runs when the app is closed, via the foreground service. */
        val monitorWhenClosed: Boolean = true,
        /** Show the top-CPU apps list on the Overview screen. */
        val showTopApps: Boolean = true,
        /** Seconds between samples. The engine's floor is 2 s. */
        val intervalSec: Int = 2,
        /** Threshold-free "screen on" hint for the widget. */
        val widgetShowBattery: Boolean = true
    )

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private fun load(): Settings = Settings(
        monitorWhenClosed = store.getSetting(KEY_MONITOR, "1") == "1",
        showTopApps = store.getSetting(KEY_TOP_APPS, "1") == "1",
        intervalSec = store.getSetting(KEY_INTERVAL, "2")?.toIntOrNull()?.coerceIn(2, 60) ?: 2,
        widgetShowBattery = store.getSetting(KEY_WIDGET_BATTERY, "1") == "1"
    )

    fun setMonitorWhenClosed(value: Boolean) = put(KEY_MONITOR, if (value) "1" else "0") {
        it.copy(monitorWhenClosed = value)
    }

    fun setShowTopApps(value: Boolean) = put(KEY_TOP_APPS, if (value) "1" else "0") {
        it.copy(showTopApps = value)
    }

    fun setIntervalSec(value: Int) = put(KEY_INTERVAL, value.coerceIn(2, 60).toString()) {
        it.copy(intervalSec = value.coerceIn(2, 60))
    }

    fun setWidgetShowBattery(value: Boolean) = put(KEY_WIDGET_BATTERY, if (value) "1" else "0") {
        it.copy(widgetShowBattery = value)
    }

    private inline fun put(key: String, value: String, transform: (Settings) -> Settings) {
        runCatching { store.putSetting(key, value) }
        _settings.value = transform(_settings.value)
    }

    companion object {
        private const val KEY_MONITOR = "android.monitor_when_closed"
        private const val KEY_TOP_APPS = "android.show_top_apps"
        private const val KEY_INTERVAL = "android.interval_sec"
        private const val KEY_WIDGET_BATTERY = "android.widget_battery"

        @Volatile
        private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(PulseMonitor.get(context).store).also { instance = it }
            }
    }
}
