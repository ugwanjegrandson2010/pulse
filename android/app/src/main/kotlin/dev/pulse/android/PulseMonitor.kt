package dev.pulse.android

import android.content.Context
import dev.pulse.android.probe.Capability
import dev.pulse.android.store.AndroidSqliteStore
import dev.pulse.core.alerts.AlertEngine
import dev.pulse.core.alerts.AlertEvent
import dev.pulse.core.alerts.defaultAlertRules
import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.store.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The monitoring engine: one process-wide owner of the probe, the pipeline, the history store,
 * the alert rules and the sampler loop.
 *
 * It is deliberately *not* tied to the Activity. The Activity and the foreground service both
 * hold it, and sampling is reference-counted, so backgrounding the UI while monitoring is on does
 * not stop the numbers — and turning monitoring off in Settings really does stop everything.
 *
 * Cadence is 2 s (pulse-10 §3): a phone does not need 1 Hz, and the battery cost of the sampler
 * is the cost the spec asks us to keep low.
 */
class PulseMonitor private constructor(context: Context) {

    private val appContext = context.applicationContext

    private val probe = AndroidProbe(appContext)
    private val pipeline = MonitorPipeline(ringCapacity = 1024)
    val store: Store = AndroidSqliteStore(appContext)
    private val rollup = RollupPipeline("local", store)
    private val alerts = AlertEngine(defaultAlertRules())
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _snapshot = MutableStateFlow(Snapshot.empty())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private val _capabilities = MutableStateFlow<List<Capability>>(emptyList())
    val capabilities: StateFlow<List<Capability>> = _capabilities.asStateFlow()

    private val _alertEvents = MutableStateFlow<List<AlertEvent>>(emptyList())
    val alertEvents: StateFlow<List<AlertEvent>> = _alertEvents.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _sampleCount = MutableStateFlow(0L)
    val sampleCount: StateFlow<Long> = _sampleCount.asStateFlow()

    private val _spec = MutableStateFlow<SystemSpec?>(null)
    /** The inventory sheet, refreshed once a minute while sampling runs. */
    val spec: StateFlow<SystemSpec?> = _spec.asStateFlow()

    private var job: Job? = null
    private var holders = 0
    // A plain JVM lock rather than a `kotlinx.coroutines` Mutex: refcounting a sampler is not a
    // suspending operation, and callers without a coroutine (the ViewModel's `onCleared`, which
    // runs after its own scope is already cancelled) must be able to hand a lease back.
    private val lock = ReentrantLock()

    // ------------------------------------------------------------------ sampling

    /**
     * Acquire one user of the sampler. Sampling starts on the first holder and stops on the last,
     * so "the service is alive" and "the UI is on screen" are independent claims that cannot
     * leave a loop running after the last of them is gone.
     *
     * Each `acquire()` must be paired with exactly one `release()` — taking a lease and only
     * cancelling the coroutine that took it leaks a holder, and a leaked holder means a sampler
     * loop that runs forever while the phone is in a pocket.
     */
    fun acquire() = lock.withLock {
        holders++
        if (holders == 1) startLocked()
    }

    fun release() = lock.withLock {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0) stopLocked()
    }

    /** Force a stop regardless of holders; used when the process is shutting down. */
    fun forceStop() = lock.withLock {
        holders = 0
        stopLocked()
    }

    private fun startLocked() {
        if (job != null) return
        _running.value = true
        job = engineScope.launch {
            var lastSpecMs = 0L
            var lastPruneMs = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                val result = runCatching { probe.collect(now) }.getOrNull()
                if (result != null) {
                    val snap = pipeline.ingest(result, now, probe.hostname, probe.platform)
                    val nowSec = now / 1000
                    for ((id, reading) in snap.readings) {
                        rollup.accept(id, nowSec, reading.value)
                    }
                    val changed = runCatching { alerts.evaluate(snap, now) }.getOrDefault(emptyList())
                    if (changed.isNotEmpty()) {
                        _alertEvents.value = alerts.recent()
                    }
                    _capabilities.value = probe.capabilities
                    _snapshot.value = snap
                    _sampleCount.value = _sampleCount.value + 1

                    // The inventory is static; refresh it once a minute for hot swaps only.
                    if (now - lastSpecMs > 60_000L) {
                        val found = runCatching { probe.spec(now) }.getOrNull()
                        if (found != null) {
                            _spec.value = found
                            pipeline.publishSpec(found)
                        }
                        lastSpecMs = now
                    }
                    // Retention pyramid maintenance, hourly: deleting is cheap, doing it every
                    // tick is not.
                    if (now - lastPruneMs > 3_600_000L) {
                        runCatching { store.prune(nowSec) }
                        lastPruneMs = now
                    }
                }
                delay(SAMPLE_INTERVAL_MS)
            }
        }
    }

    private fun stopLocked() {
        job?.cancel()
        job = null
        _running.value = false
        // The store is deliberately NOT closed here: Settings and History still read history
        // while monitoring is off. It is closed only when the process goes away.
    }

    // ------------------------------------------------------------------ helpers used by the UI

    /** Ring-buffer history for the live charts (in-memory, this session). */
    fun history(series: String, fromMs: Long = Long.MIN_VALUE) = pipeline.history(series, fromMs)

    /** Min/avg/max over the ring buffer's window. */
    fun stats(series: String, fromMs: Long = Long.MIN_VALUE) = pipeline.stats(series, fromMs)

    /** The full live snapshot, for screens that want the whole map. */
    fun pipelineSnapshot(): Snapshot = pipeline.lastSnapshot

    /** Hand the elevated tier to the probe (and take it back when it dies). */
    fun setTier(tier: ProcessTier?) {
        probe.tier = tier
    }

    fun acknowledgeAlert(ruleId: Long) {
        alerts.acknowledge(ruleId)
        _alertEvents.value = alerts.recent()
    }

    fun readSeries(series: String, fromSec: Long, toSec: Long, res: Int) =
        runCatching { store.readSeries(series, fromSec, toSec, res) }.getOrDefault(emptyList())

    fun bestResolution(spanSec: Long) = store.bestResolution(spanSec)

    fun storeStats() = runCatching { store.stats() }.getOrDefault(
        dev.pulse.core.store.StoreStats(0, 0, 0)
    )

    companion object {
        const val SAMPLE_INTERVAL_MS = 2_000L

        @Volatile
        private var instance: PulseMonitor? = null

        /** Process-wide singleton: the service and the UI must observe the *same* sampler. */
        fun get(context: Context): PulseMonitor =
            instance ?: synchronized(this) {
                instance ?: PulseMonitor(context.applicationContext).also { instance = it }
            }
    }
}
