package dev.pulse.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pulse.android.probe.Capabilities
import dev.pulse.core.metrics.MetricRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The probe's honesty contract, checked on the machine it describes.
 *
 * Everything else about AndroidProbe is verified by fixture tests over its parsers; what only a
 * real device can show is the *consistency* rule: a source the kernel will not let this app read
 * must produce an explanation, and a source it will read must produce a real value. The failure
 * this test exists to catch is the silent one — a number that is present but invented, or a
 * "denied" label sitting next to data that was actually collected.
 *
 * Method names are camelCase on purpose: DEX below version 040 — which `minSdk 26` compiles
 * to — rejects space characters in a SimpleName, so a backticked name with spaces fails at
 * `dexBuilder`, not at test time. `packaging/android/typecheck.sh` gate 5 enforces this.
 */
@RunWith(AndroidJUnit4::class)
class ProbeHonestyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyEmittedSeriesIsRegistered() {
        val probe = AndroidProbe(context)
        val now = System.currentTimeMillis()
        val readings = probe.collect(now).readings + probe.collect(now + 2_000).readings
        val unknown = readings.filter { MetricRegistry.defOrNull(it.series) == null }
        assertTrue(
            "the probe invented ids the registry does not know: " +
                unknown.map { it.series }.distinct().joinToString(),
            unknown.isEmpty()
        )
    }

    @Test
    fun refusedSourceIsLabelledNeverGuessed() {
        val probe = AndroidProbe(context)
        probe.collect(System.currentTimeMillis())
        val second = probe.collect(System.currentTimeMillis() + 2_000)

        assertTrue("capabilities are how the app explains itself", probe.capabilities.isNotEmpty())
        probe.capabilities.forEach { capability ->
            assertTrue(
                "capability ${capability.id} has no explanation for its state",
                capability.why.isNotBlank()
            )
        }

        // /proc/meminfo is the canonical case: readable on every Android build, but if a future
        // platform locks it down, "0 bytes" would be a lie and the reason is the product.
        val memReadable = File("/proc/meminfo").canRead()
        val mem = second.readings.firstOrNull { it.series == "mem.total.bytes" }
        if (memReadable) {
            assertNotNull("meminfo is readable here, so a total must be reported", mem)
            assertNotNull("and it must be a value, not an explanation", mem!!.value)
            assertTrue("a total memory of 0 would be an invented number", mem.value!! > 0)
        } else {
            assertEquals(
                "meminfo is not readable here: the probe must report the gap, not a number",
                null,
                mem?.value
            )
        }

        // The own-process row: capability state must track /proc/self/stat exactly.
        val selfCap = probe.capabilities.firstOrNull { it.id == Capabilities.PROCESSES_SELF }
        assertNotNull("the own-process capability is always reported", selfCap)
        assertEquals(
            "the capability state must follow the actual readability of /proc/self/stat",
            File("/proc/self/stat").canRead(),
            selfCap!!.isOk
        )
    }

    @Test
    fun sampleIsWellFormedAndIncludesThisProcess() {
        val probe = AndroidProbe(context)
        val now = System.currentTimeMillis()
        probe.collect(now)
        val second = probe.collect(now + 2_000)

        val cpu = second.readings.firstOrNull { it.series == "cpu.total.pct" }
        if (cpu?.value != null) {
            assertTrue("CPU above 100 % means a tick arithmetic bug", cpu.value!! in 0.0..100.0)
        }
        val mem = second.readings.firstOrNull { it.series == "mem.total.bytes" }
        if (mem?.value != null) {
            assertTrue("memory must be reported in bytes", mem.value!! > 1.0e6)
        }

        assertTrue(
            "the T0 floor is one row — this process — so a sample must never come back empty",
            second.processes.isNotEmpty()
        )
        assertTrue(
            "the row must be this app's own process, not a borrowed one",
            second.processes.any { it.pid.toLong() == android.os.Process.myPid().toLong() }
        )
    }
}
