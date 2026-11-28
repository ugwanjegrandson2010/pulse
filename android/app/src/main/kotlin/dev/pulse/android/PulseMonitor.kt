package dev.pulse.android

import android.content.Context
import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.store.MemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives the same `MonitorPipeline` the desktop app uses, at a 2 s cadence — a phone does not
 * need 1 Hz, and a slower cadence is kinder to the battery.
 *
 * History is kept in memory for the session ([MemoryStore]). A persistent SQLite store for
 * Android is not written yet, so the app says "this session only" rather than pretending to keep
 * history.
 */
class PulseMonitor(context: Context, private val scope: CoroutineScope) {

    private val probe = AndroidProbe(context)
    private val pipeline = MonitorPipeline(ringCapacity = 1024)

    /** Session history. Read-only to callers; a persistent Android store is a follow-up. */
    val store = MemoryStore()

    private val rollup = RollupPipeline("local", store)

    private val _snapshot = MutableStateFlow(Snapshot.empty())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    @Volatile
    var spec: SystemSpec? = null
        private set

    private var job: Job? = null

    fun start(intervalMs: Long = 2_000L) {
        if (job != null) return
        job = scope.launch(Dispatchers.Default) {
            var lastSpecMs = 0L
            while (true) {
                val now = System.currentTimeMillis()
                val result = runCatching { probe.collect(now) }.getOrNull()
                if (result != null) {
                    val snap = pipeline.ingest(result, now, probe.hostname, probe.platform)
                    val nowSec = now / 1000
                    for ((id, reading) in snap.readings) {
                        val value = reading.value
                        if (value != null) rollup.accept(id, nowSec, value)
                    }
                    _snapshot.value = snap
                    // The inventory is static; refresh it once a minute in case of a hot swap.
                    if (now - lastSpecMs > 60_000L) {
                        spec = runCatching { probe.spec(now) }.getOrNull()
                        lastSpecMs = now
                    }
                }
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
