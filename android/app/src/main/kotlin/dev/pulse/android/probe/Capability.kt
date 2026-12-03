package dev.pulse.android.probe

/**
 * What the platform will actually give this app, and why.
 *
 * Android hides most of a machine from a normal app (pulse-10 §2). Rather than showing a number
 * that is quietly wrong or silently zero, every source carries its own state and the reason it is
 * in that state, and the UI renders the reason — this is the honesty contract the spec calls the
 * product's test.
 */
enum class CapState {
    /** The source produced data this run. */
    OK,

    /** The platform refused the read (SELinux, Android version, missing special access). */
    DENIED,

    /** The device has no such sensor or the API does not exist here. */
    UNSUPPORTED,

    /** The read needs the Shizuku/root tier, which is not granted. */
    ELEVATED
}

data class Capability(
    val id: String,
    val label: String,
    val state: CapState,
    val why: String,
    /** When the state is [CapState.ELEVATED], what unlocks it. */
    val unlock: String? = null
) {
    val isOk: Boolean get() = state == CapState.OK
}

object Capabilities {
    const val CPU_SYSTEM = "cpu.system"
    const val CPU_OWN = "cpu.own"
    const val CPU_HEADROOM = "cpu.headroom"
    const val CPU_PRESSURE = "cpu.pressure"
    const val LOAD = "sys.load"
    const val MEMINFO = "mem"
    const val NETWORK = "net"
    const val BATTERY = "battery"
    const val THERMAL = "thermal"
    const val THERMAL_RAW = "thermal.raw"
    const val SYSFS_FREQ = "freq"
    const val PROCESSES_SELF = "proc.self"
    const val PROCESSES_ALL = "proc.all"
    const val GPU = "gpu"
    const val STORAGE = "storage"

    /** The three sentences the process screen must be able to show, verbatim from pulse-10 §9. */
    const val SHIZUKU_COPY_ID = "shizuku.copy"

    val shizukuUnlock: String =
        "Optional. Android hides other apps' processes from normal apps. Shizuku grants Pulse the same view ADB has — no root, revocable at any time."
}
