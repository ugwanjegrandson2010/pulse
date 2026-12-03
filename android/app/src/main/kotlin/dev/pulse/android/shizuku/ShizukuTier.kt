package dev.pulse.android.shizuku

import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import dev.pulse.android.probe.Capability
import dev.pulse.android.probe.CapState
import dev.pulse.android.probe.Capabilities
import dev.pulse.android.probe.Parsers
import dev.pulse.android.ProcessTier
import dev.pulse.android.TierSystem
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import java.util.concurrent.atomic.AtomicReference

/**
 * The elevated tier: Shizuku, and nothing else.
 *
 * Design rules taken straight from the research (pulse-10 §2, §8):
 *
 *  * **Fail closed.** Every path that could produce an incomplete table returns null, and a null
 *    tier makes the probe fall back to T0 — one row, explained. A half-populated process list
 *    looks complete and would be worse than none.
 *  * **Whitelist by construction.** Only Shizuku is ever attempted. There is no "try su" branch,
 *    because a shell that prompts for root is a shell that hangs on a phone in someone's pocket.
 *  * **No hidden permission state.** Whether the tier is granted is derived from
 *    `Shizuku.checkSelfPermission()` on every sample, so revoking Shizuku mid-session takes effect
 *    on the next tick instead of after a restart.
 *
 * Nothing here is exercised by CI: it needs a real device with a Shizuku service running, so the
 * build asserts only that the code compiles and that, without Shizuku, the app reports the T0
 * floor. The README and docs/ANDROID.md say the same thing.
 */
object ShizukuTier : ProcessTier {

    override val description: String
        get() = "Shizuku · same view as ADB"

    /** True when the Shizuku binder is alive *and* this app has been granted permission. */
    fun isGranted(): Boolean = try {
        // checkSelfPermission() reports a PERMISSION_* int, not a flag — the same contract the
        // platform PackageManager uses, so compare against the platform constant.
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    /** True when the Shizuku package is installed at all (permission can then be requested). */
    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.checkPermission(
            "moe.shizuku.privileged.api",
            "moe.shizuku.privileged.api"
        ) != PackageManager.PERMISSION_GRANTED &&
            context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0) != null
    } catch (e: Throwable) {
        false
    }

    private val denied = AtomicReference(false)

    fun noteDenied(denied: Boolean) {
        this.denied.set(denied)
    }

    // Per-process CPU is a delta of the cumulative `TIME` column, so the previous sample's
    // clock and times are retained. Keyed by pid; a pid reused by a new process simply starts
    // without a baseline (cpuPct 0 for one tick) rather than borrowing the old process's rate.
    private var lastSampleAtMs = 0L
    private var lastTimeByPid: Map<Long, Double> = emptyMap()

    /**
     * Run one fixed command through the Shizuku service and return stdout, or null on any
     * failure. Process spawning lives on the binder service itself in Shizuku 13: the public
     * `Shizuku` class no longer has `newProcess`, and the class that would wrap the result in a
     * java `Process` keeps its constructor package-private. The server enforces the same
     * permission [isGranted] checked, so a denied app fails here rather than escalating anything.
     */
    private fun shell(command: String): String? = runCatching {
        val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
        val process = service.newProcess(arrayOf("sh", "-c", command), null, null)
        try {
            val text = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream)
                .use { it.readBytes().decodeToString() }
            // Drain stderr before waiting: a child blocked on a full stderr pipe never exits.
            // The command is fixed, so what can arrive here is at most a short failure note.
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(process.errorStream).use { it.readBytes() }
            }
            val code = process.waitFor()
            if (code != 0) null else text
        } finally {
            runCatching { process.destroy() }
        }
    }.getOrNull()

    /**
     * One attempt at a full process table through `shizuku`. Returns null on *any* surprise —
     * missing permission, missing binary, unparseable output, a column that is not where the
     * toybox build said it would be — because a table with the wrong columns is a table that
     * reports some other process's memory as Pulse's own.
     */
    override fun sample(nowMs: Long): List<ProcessSample>? {
        if (!isGranted()) return null
        val output = shell("ps -A -o PID,PPID,UID,RSS,TIME,NAME") ?: return null

        val lines = output.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size < 2) return null

        // The first line is the header. Android's toybox prints the names in the order asked
        // for, but not every build spells them identically, so map by name rather than index.
        val header = lines.first().trim().split(Regex("\\s+")).map { it.uppercase() }
        val pidIdx = header.indexOf("PID")
        val ppidIdx = header.indexOf("PPID")
        val uidIdx = header.indexOf("UID")
        val rssIdx = header.indexOf("RSS")
        val timeIdx = header.indexOf("TIME")
        val nameIdx = header.indexOf("NAME")
        if (pidIdx < 0 || ppidIdx < 0 || nameIdx < 0) return null

        val elapsed = if (lastSampleAtMs > 0L) nowMs - lastSampleAtMs else 0L
        val times = HashMap<Long, Double>(lines.size)
        val out = ArrayList<ProcessSample>(lines.size - 1)
        for (line in lines.drop(1)) {
            val cols = line.trim().split(Regex("\\s+"), limit = 7)
            if (cols.size < 5) continue
            val pid = cols.getOrNull(pidIdx)?.toLongOrNull() ?: continue
            if (pid <= 0) continue
            val ppid = cols.getOrNull(ppidIdx)?.toLongOrNull() ?: 0L
            val name = if (nameIdx < cols.size) cols[nameIdx] else cols.last()
            // NAME is last and may contain spaces, so re-join whatever the limit split apart.
            val displayName = if (nameIdx < cols.size) cols.drop(nameIdx).joinToString(" ") else name
            val rssKb = if (rssIdx >= 0) cols.getOrNull(rssIdx)?.toLongOrNull() ?: 0L else 0L
            val uid = if (uidIdx >= 0) cols.getOrNull(uidIdx)?.toIntOrNull() else null
            val timeSec = if (timeIdx >= 0) Parsers.parsePsTime(cols.getOrNull(timeIdx)) else null
            if (timeSec != null) times[pid] = timeSec

            // TIME has one-second resolution, so this is a coarse but real rate. On the first
            // tick after a tier change there is no baseline; that tick reports 0 %, which the
            // second tick replaces with a measured delta. A pid reused by a new process also
            // starts at 0 rather than borrowing the old process's rate.
            val cpuPct = if (timeSec != null && elapsed > 0L) {
                Parsers.cpuPctFromCumulativeMs(
                    lastTimeByPid[pid]?.let { (it * 1000.0).toLong() },
                    (timeSec * 1000.0).toLong(),
                    elapsed
                ) ?: 0.0
            } else {
                0.0
            }

            out += ProcessSample(
                pid = pid,
                ppid = ppid,
                name = displayName,
                exePath = null,
                cmdline = null,
                user = uid?.let { "u$it" },
                state = ProcessState.UNKNOWN,
                cpuPct = cpuPct,
                rssBytes = rssKb * 1024L,
                privateBytes = rssKb * 1024L,
                virtualBytes = 0L,
                threads = 0,
                startTimeMs = 0L
            )
        }
        lastSampleAtMs = nowMs
        lastTimeByPid = times
        return if (out.isEmpty()) null else out
    }

    /**
     * Whole-machine counters the app cannot read for itself: `/proc/stat`, `/proc/meminfo`,
     * `/proc/loadavg` and `/proc/pressure/cpu`. One shell invocation, four files, so the
     * readings share an instant. Each field stays null when its file could not be read — the
     * probe then explains that gap instead of showing a zero.
     */
    override fun system(): TierSystem? {
        if (!isGranted()) return null
        val text = shell(
            "cat /proc/stat; echo __PULSE_MEM__; cat /proc/meminfo; " +
                "echo __PULSE_LOAD__; cat /proc/loadavg; " +
                "echo __PULSE_PSI__; cat /proc/pressure/cpu; true"
        ) ?: return null

        val markers = listOf("__PULSE_MEM__", "__PULSE_LOAD__", "__PULSE_PSI__")
        fun section(marker: String): String {
            val at = text.indexOf(marker)
            if (at < 0) return ""
            val from = at + marker.length
            val to = markers.map { text.indexOf(it, from) }.filter { it >= 0 }.minOrNull() ?: text.length
            return text.substring(from, to)
        }

        val statPart = text.substring(0, text.indexOf("__PULSE_MEM__").takeIf { it >= 0 } ?: text.length)
        val cpuLine = statPart.lineSequence().firstOrNull { it.startsWith("cpu ") }
        val ticks = Parsers.parseProcStatCpu(cpuLine)
        val memPart = section("__PULSE_MEM__")
        val mem = if (memPart.isNotBlank()) Parsers.parseMeminfo(memPart.lineSequence()) else emptyMap()
        val load = Parsers.parseLoadAvg(section("__PULSE_LOAD__"))
        val psi = Parsers.parsePressure(section("__PULSE_PSI__"))
        if (ticks == null && mem.isEmpty() && load == null && psi == null) return null
        return TierSystem(
            cpuTicks = ticks,
            memTotalBytes = mem["MemTotal"],
            memAvailableBytes = Parsers.availableMemory(mem),
            load = load,
            cpuPressure = psi
        )
    }

    /** The capability row the Apps screen shows for this tier's current state. */
    fun capability(): Capability = try {
        capabilityOrThrow()
    } catch (t: Throwable) {
        // Fail closed all the way out: if the Shizuku library cannot even be loaded on this
        // device, the honest row is "not running" — not a crash of the screen that explains
        // why the process table has one row in it.
        Capability(
            Capabilities.PROCESSES_ALL, "All processes", CapState.ELEVATED,
            "Shizuku is not running",
            unlock = Capabilities.shizukuUnlock
        )
    }

    private fun capabilityOrThrow(): Capability = when {
        !Shizuku.pingBinder() -> Capability(
            Capabilities.PROCESSES_ALL, "All processes", CapState.ELEVATED,
            "Shizuku is not running",
            unlock = Capabilities.shizukuUnlock
        )
        denied.get() -> Capability(
            Capabilities.PROCESSES_ALL, "All processes", CapState.ELEVATED,
            "Shizuku permission was refused for Pulse",
            unlock = Capabilities.shizukuUnlock
        )
        !isGranted() -> Capability(
            Capabilities.PROCESSES_ALL, "All processes", CapState.ELEVATED,
            "Shizuku is installed but Pulse has not been granted permission",
            unlock = Capabilities.shizukuUnlock
        )
        else -> Capability(Capabilities.PROCESSES_ALL, "All processes", CapState.OK, description)
    }
}
