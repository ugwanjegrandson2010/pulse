package dev.pulse.android.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pulse.core.model.Reading
import dev.pulse.core.model.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The widget's honesty contract (pulse-10 §5, §14): "Live" may only be shown while the sampler is
 * actually pushing, and anything else must carry an explicit "as of" timestamp.
 *
 * The widget itself is a Glance composable and is exercised on the emulator; what is testable
 * here — and what the claim actually rests on — is the data behind that label: pushed values are
 * persisted so a cold process can restore them, and *stopping* flips `live` without discarding
 * the numbers, because a stale value shown as live is exactly the lie the spec forbids.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetUpdaterTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun snapshot(cpu: Double = 37.5): Snapshot {
        val at = 1_700_000_000_000L
        return Snapshot(
            atMs = at,
            monoMs = 12_345L,
            uptimeSec = 3600.0,
            readings = mapOf(
                "cpu.total.pct" to Reading.ok("cpu.total.pct", cpu, at),
                "mem.used.bytes" to Reading.ok("mem.used.bytes", 4.0e9, at),
                "mem.total.bytes" to Reading.ok("mem.total.bytes", 8.0e9, at),
                "power.battery.pct" to Reading.ok("power.battery.pct", 88.0, at)
            )
        )
    }

    @Test
    fun `a pushed sample is recorded as live and persisted for a cold process`() {
        WidgetUpdater.push(context, snapshot(), paused = false)

        val latest = WidgetUpdater.restore(context)!!
        assertTrue("monitoring is running, so the widget may say Live", latest.live)
        assertEquals(37.5, latest.cpuPct!!, 0.001)
        assertEquals(88.0, latest.batteryPct!!, 0.001)

        // Persisted, not just held in memory: the platform can rebuild the widget in a process
        // where this app has never run, and an unlabelled blank would read as "no data" rather
        // than "these are the last numbers seen, at this time".
        val store = dev.pulse.android.PulseMonitor.get(context).store
        assertEquals(latest.atMs.toString(), store.getSetting(WidgetUpdater.KEY_AT))
        assertEquals("1", store.getSetting(WidgetUpdater.KEY_LIVE))
        assertEquals("37.5", store.getSetting(WidgetUpdater.KEY_CPU))
    }

    @Test
    fun `stopping keeps the numbers but must stop claiming to be live`() {
        WidgetUpdater.push(context, snapshot(cpu = 12.0), paused = true)
        val paused = WidgetUpdater.restore(context)!!
        assertFalse("paused monitoring may never render as Live", paused.live)
        assertEquals(12.0, paused.cpuPct!!, 0.001)

        val asOf = paused.atMs
        WidgetUpdater.pushStopped(context)
        val stopped = WidgetUpdater.restore(context)!!
        assertFalse("a stopped sampler is stale by definition", stopped.live)
        // The timestamp is *not* moved forward: "as of HH:mm" must name the moment the number
        // was actually measured, not the moment the service noticed it had stopped.
        assertEquals(asOf, stopped.atMs)
        assertEquals(12.0, stopped.cpuPct!!, 0.001)

        val store = dev.pulse.android.PulseMonitor.get(context).store
        assertEquals("0", store.getSetting(WidgetUpdater.KEY_LIVE))
        assertEquals("12.0", store.getSetting(WidgetUpdater.KEY_CPU))
    }

    @Test
    fun `restore reads back the persisted record when asked for one`() {
        WidgetUpdater.push(context, snapshot(), paused = false)
        val restored = WidgetUpdater.restore(context)
        assertNotNull(restored)
        assertEquals(1_700_000_000_000L, restored!!.atMs)
        assertEquals(37.5, restored.cpuPct!!, 0.001)
        assertEquals(88.0, restored.batteryPct!!, 0.001)
    }
}
