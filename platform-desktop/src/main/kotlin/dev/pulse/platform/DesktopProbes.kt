package dev.pulse.platform

import dev.pulse.core.model.ProcessSample
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import dev.pulse.core.demo.DemoScenario
import dev.pulse.core.demo.ScenarioLibrary
import dev.pulse.core.demo.SyntheticMachine                       // deterministic, seeded, no OS reads
import dev.pulse.core.model.SystemSpec

/**
 * Chooses the best probe this platform can actually support.
 *
 * Linux gets the dependency-free probe, which reads /proc, /sys and SMBIOS directly. Windows and
 * macOS get OSHI. If OSHI fails to initialise (locked-down WMI, unusual JRE), the app does not
 * crash: it falls back to the demo probe and says so in Diagnostics.
 */
object DesktopProbes {

    data class Selection(val probe: Probe, val note: String)

    fun create(): Selection {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("linux")) {
            return Selection(LinuxProbe(), "Linux /proc + /sys + SMBIOS")
        }
        return runCatching {
            Selection(OshiProbe(), "OSHI ${System.getProperty("os.name")}")
        }.getOrElse { error ->
            Selection(DemoProbe(ScenarioLibrary.all.first()), "Demo (probe unavailable: ${error.message})")
        }
    }
}

/** Wraps [SyntheticMachine] behind the [Probe] contract, for demo mode and previews. */
class DemoProbe(private val scenario: DemoScenario) : Probe {
    private val machine = SyntheticMachine(scenario)
    override val platform: String = "Demo · ${scenario.title}"
    override val hostname: String = machine.snapshot().hostname

    override fun collect(nowMs: Long): ProbeResult {
        val snap = machine.snapshot(nowMs)
        return ProbeResult(snap.readings.values.toList(), snap.processes)
    }

    override fun spec(nowMs: Long): SystemSpec = machine.spec()
}

/** A probe that reports nothing, used by `--selftest` to prove the unavailable path. */
class EmptyProbe : Probe {
    override val platform: String = "Empty"
    override val hostname: String = "empty"
    override fun collect(nowMs: Long): ProbeResult = ProbeResult(emptyList())
    override fun spec(nowMs: Long): SystemSpec? = null
}

/** A process action, kept separate from the probe so the UI cannot call it by accident. */
enum class ProcessAction(val wire: String, val label: String) {
    END("end", "End process"),
    SUSPEND("suspend", "Suspend"),
    RESUME("resume", "Resume"),
    PRIORITY_LOW("low", "Lower priority"),
    PRIORITY_NORMAL("normal", "Normal priority");

    companion object {
        fun parse(id: String): ProcessAction? = entries.firstOrNull { it.wire == id }
    }
}

data class ActionResult(
    val ok: Boolean,
    val message: String,
    val elevated: Boolean = false,
    val needsElevation: Boolean = false
)
