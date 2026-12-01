package dev.pulse.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pulse.android.probe.Capability
import dev.pulse.core.alerts.AlertEvent
import dev.pulse.core.metrics.Bucket
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.store.StoreStats
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The single point of contact between Compose and the monitoring engine.
 *
 * Everything the UI shows is a `StateFlow` from [PulseMonitor], so there is exactly one place a
 * number can come from and no screen can invent a value. The ViewModel also owns the sampling
 * lease: it holds it for as long as it exists and hands it back in `onCleared`, while the
 * foreground service holds an independent one — so turning either off leaves the other running.
 */
class MonitorViewModel(app: Application) : AndroidViewModel(app) {

    val monitor: PulseMonitor = PulseMonitor.get(app)
    val settings: SettingsRepository = SettingsRepository.get(app)

    val snapshot: StateFlow<Snapshot> = monitor.snapshot
    val capabilities: StateFlow<List<Capability>> = monitor.capabilities
    val alerts: StateFlow<List<AlertEvent>> = monitor.alertEvents
    val running: StateFlow<Boolean> = monitor.running
    val appSettings: StateFlow<SettingsRepository.Settings> = settings.settings
    val spec: StateFlow<SystemSpec?> = monitor.spec

    private val _history = MutableStateFlow<List<Bucket>>(emptyList())
    val history: StateFlow<List<Bucket>> = _history.asStateFlow()

    private val _storeStats = MutableStateFlow(StoreStats(0, 0, 0))
    val storeStats: StateFlow<StoreStats> = _storeStats.asStateFlow()

    private var lease: Job? = null
    private var leaseHeld = false
    private var historyJob: Job? = null

    init {
        // Take the sampling lease for the life of the screen. The service takes its own; each
        // releases independently, so neither can stop the other.
        lease = viewModelScope.launch {
            monitor.acquire()
            leaseHeld = true
        }
        refreshStoreStats()
    }

    fun setTier(tier: ProcessTier?) = monitor.setTier(tier)

    /**
     * The newest [points] samples of a series for a live sparkline, gaps included as nulls.
     * Reading the ring buffer on every recomposition is intentional: it is an array copy of at
     * most 1024 elements and it keeps the chart from ever lagging one sample behind the number
     * printed next to it.
     */
    fun chartSeries(series: String, points: Int = 120): List<Double?> {
        val history = runCatching { monitor.history(series) }.getOrNull() ?: return emptyList()
        if (history.isEmpty) return emptyList()
        val values = history.values.toList()
        return if (values.size <= points) values else values.takeLast(points)
    }

    fun acknowledge(ruleId: Long) = monitor.acknowledgeAlert(ruleId)

    /**
     * Load a history window. Kept as a job so a rapid range change cancels the previous read
     * instead of racing it and painting an old window after a new one was requested.
     */
    fun loadHistory(series: String, fromSec: Long, toSec: Long) {
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            val res = runCatching { monitor.bestResolution(toSec - fromSec) }.getOrDefault(60)
            _history.value = runCatching { monitor.readSeries(series, fromSec, toSec, res) }
                .getOrDefault(emptyList())
        }
    }

    fun refreshStoreStats() {
        viewModelScope.launch { _storeStats.value = monitor.storeStats() }
    }

    override fun onCleared() {
        // Cancelling the coroutine that *took* the lease gives nothing back — it has long since
        // finished — so the lease must be released explicitly, here, after the scope that took it
        // is gone. Skipping this leaks a holder and the sampler keeps running forever.
        lease?.cancel()
        lease = null
        if (leaseHeld) {
            leaseHeld = false
            runCatching { monitor.release() }
        }
        super.onCleared()
    }

    companion object {
        /** One-shot sampling lease used by the foreground service (it has no ViewModel). */
        suspend fun acquireForService(context: android.content.Context) {
            PulseMonitor.get(context).acquire()
        }

        suspend fun releaseForService(context: android.content.Context) {
            PulseMonitor.get(context).release()
        }
    }
}
