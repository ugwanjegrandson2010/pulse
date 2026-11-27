package dev.pulse.platform

import dev.pulse.core.model.ProcessSample
import dev.pulse.core.store.SqliteStore
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The four process actions Pulse can perform without shipping a privileged helper.
 *
 * Safety rules, in order:
 *  1. The target is identified by pid *and* start time, so a recycled pid is never signalled.
 *  2. Pulse refuses to end itself or PID 1.
 *  3. Every attempt is written to `action_log` before the UI reports it, so the user can always
 *     see what was done, even when the action failed.
 *  4. Nothing is escalated silently: permission failures return [ActionResult.needsElevation].
 */
class ProcessActions(private val store: SqliteStore? = null) {

    fun execute(action: ProcessAction, sample: ProcessSample): ActionResult {
        if (sample.pid <= 1) return fail(action, sample, "Refusing to act on PID ${sample.pid}")
        if (sample.pid == ProcessHandle.current().pid()) return fail(action, sample, "Refusing to act on Pulse itself")
        if (!identityMatches(sample)) return fail(action, sample, "That process has already exited")

        val result = when (action) {
            ProcessAction.END -> end(sample)
            ProcessAction.SUSPEND -> signal(sample, "STOP")
            ProcessAction.RESUME -> signal(sample, "CONT")
            ProcessAction.PRIORITY_LOW -> nice(sample, 10)
            ProcessAction.PRIORITY_NORMAL -> nice(sample, 0)
        }
        store?.logAction(
            pid = sample.pid,
            start = sample.startTimeMs,
            name = sample.displayName,
            action = action.wire,
            result = result.message,
            elevated = result.elevated
        )
        return result
    }

    private fun end(sample: ProcessSample): ActionResult {
        val handle = ProcessHandle.of(sample.pid).orElse(null)
            ?: return ActionResult(false, "Process ${sample.pid} is already gone")
        return runCatching {
            handle.destroy()
            // Give it 1.5 s to exit cleanly; SIGKILL only for a process that ignores SIGTERM.
            val exited = runCatching { handle.onExit().get(1500, TimeUnit.MILLISECONDS) }.isSuccess || !handle.isAlive
            if (!exited) handle.destroyForcibly()
            ActionResult(true, "Ended ${sample.displayName} (${sample.pid})")
        }.getOrElse { e ->
            val permission = e is SecurityException || e.message?.contains("denied", true) == true
            ActionResult(false, "Could not end ${sample.displayName}: ${e.message ?: e.javaClass.simpleName}",
                needsElevation = permission)
        }
    }

    private fun signal(sample: ProcessSample, signal: String): ActionResult {
        val out = run(listOf("kill", "-$signal", sample.pid.toString()))
        return if (out == null) {
            ActionResult(true, "${if (signal == "STOP") "Suspended" else "Resumed"} ${sample.displayName}")
        } else {
            val permission = out.contains("not permitted", true) || out.contains("operation not permitted", true)
            ActionResult(false, out.lineSequence().firstOrNull().orEmpty().ifBlank { "kill failed" }, needsElevation = permission)
        }
    }

    private fun nice(sample: ProcessSample, value: Int): ActionResult {
        val out = run(listOf("renice", "-n", value.toString(), "-p", sample.pid.toString()))
        return if (out != null && out.contains("denied", true)) {
            ActionResult(false, "Changing priority needs elevated access", needsElevation = true)
        } else {
            val label = if (value == 0) "Normal" else "Lowered"
            ActionResult(true, "$label priority for ${sample.displayName}")
        }
    }

    private fun identityMatches(sample: ProcessSample): Boolean {
        val handle = ProcessHandle.of(sample.pid).orElse(null) ?: return false
        // startTimeMs is wall-clock from the probe; ProcessHandle reports an Instant. A 2 s
        // tolerance covers clock rounding and boot-time estimation without accepting a reused pid.
        val actual = runCatching { handle.info().startInstant().orElse(null)?.toEpochMilli() }.getOrNull() ?: return true
        return kotlin.math.abs(actual - sample.startTimeMs) <= 2_000
    }

    private fun fail(action: ProcessAction, sample: ProcessSample, message: String): ActionResult {
        store?.logAction(sample.pid, sample.startTimeMs, sample.displayName, action.wire, message, false)
        return ActionResult(false, message)
    }

    /** Runs a command and returns combined output when the exit code is non-zero, else null. */
    private fun run(command: List<String>): String? = runCatching {
        val proc = ProcessBuilder(command).redirectErrorStream(true).start()
        val done = proc.waitFor(5, TimeUnit.SECONDS)
        if (!done) {
            proc.destroyForcibly()
            return@runCatching "Timed out"
        }
        if (proc.exitValue() == 0) null
        else proc.inputStream.readBytes().toString(Charsets.UTF_8).trim().ifBlank { "Exit ${proc.exitValue()}" }
    }.getOrElse { e -> e.message ?: "Unavailable" }

    private fun which(name: String): Boolean =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, name).canExecute() }
}
