package dev.pulse.tui

import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.pipeline.ProbeResult
import dev.pulse.core.store.SqliteStore
import org.jline.terminal.Size
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import org.jline.utils.InfoCmp
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * The headless terminal interface. Runs the same pipeline as the desktop app — same probes,
 * same store, same honesty rules — and renders it as a full-screen terminal UI.
 *
 * Two threads meet at [TuiState]: the sampler owns `MonitorPipeline` + the store, everything
 * else (input, drawing) runs on the calling thread. [TuiState.buildView] produces an immutable
 * frame input, so rendering is a pure function of what it sees.
 */
class Tui(
    private val pipeline: MonitorPipeline,
    private val store: SqliteStore,
    private val probe: Probe,
    private val rollup: RollupPipeline?,
    private val dataDir: String,
    private val version: String,
    private val demo: Boolean,
    private val maxFrames: Int,
    private val depth: ColorDepth,
    private val probeNote: String
) {

    private val state = TuiState(version, dataDir, probeNote, demo)
    private val queue = ArrayBlockingQueue<Press>(256)

    @Volatile private var running = true
    @Volatile private var lastCols = 80
    @Volatile private var lastRows = 24
    @Volatile private var lastHistoryFetchMs = 0L

    fun run(): Int {
        val t = openTerminal() ?: return 2
        val savedAttributes = runCatching { t.attributes }.getOrNull()
        try {
            runCatching {
                t.puts(InfoCmp.Capability.clear_screen)
                t.flush()
            }
            val sampler = Thread(::sampleLoop, "pulse-tui-sampler").apply {
                isDaemon = true
                start()
            }
            val input = Thread({ inputLoop(t) }, "pulse-tui-input").apply {
                isDaemon = true
                start()
            }
            drawLoop(t)
            running = false
            input.interrupt()
            sampler.interrupt()
        } finally {
            running = false
            runCatching {
                savedAttributes?.let { t.attributes = it }
                t.close()
            }
        }
        return 0
    }

    // ---------------------------------------------------------------- terminal

    private fun openTerminal(): Terminal? {
        val t = runCatching {
            TerminalBuilder.builder()
                .system(true)
                .dumb(true) // honour TERM=dumb with a plain (non-raw) terminal
                .jna(true)
                .jansi(false)
                .build()
        }.getOrElse { err ->
            System.err.println("pulse --tui: no terminal (${err.message})")
            return null
        }
        if ((t.type ?: "").startsWith("dumb")) {
            System.err.println("pulse --tui: dumb terminal — rendering without keyboard input")
        } else {
            runCatching { t.enterRawMode() }.onFailure { err ->
                System.err.println("pulse --tui: raw mode unavailable (${err.message}); no keyboard input")
            }
        }
        return t
    }

    private fun size(t: Terminal): Pair<Int, Int> {
        val s = runCatching { t.size }.getOrNull() ?: Size(lastCols, lastRows)
        val c = if (s.columns > 0) s.columns else lastCols
        val r = if (s.rows > 0) s.rows else lastRows
        lastCols = c
        lastRows = r
        return c to r
    }

    // ---------------------------------------------------------------- threads

    /** Owns the pipeline: collect → ingest → alerts → rollup, at the state's sample rate. */
    private fun sampleLoop() {
        var lastFlushMs = System.currentTimeMillis()
        while (running) {
            if (state.paused) {
                // Paused sampling is a real pause: no ticks, no writes, no history.
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }
            val startedAt = System.currentTimeMillis()
            try {
                tickOnce()
            } catch (err: Throwable) {
                state.note("sample failed: ${err.message ?: err::class.simpleName}", Fg.BAD)
            }
            val now = System.currentTimeMillis()
            if (now - lastFlushMs >= 60_000) {
                // Persist every minute so History is readable during the session and survives a
                // crash; flushing only on shutdown would leave the store empty until an exit.
                runCatching { rollup?.flush(now / 1000) }
                lastFlushMs = now
            }
            val elapsed = now - startedAt
            val wait = max(0L, state.intervalMs - elapsed)
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun tickOnce() {
        val now = System.currentTimeMillis()
        val result = runCatching { probe.collect(now) }.getOrElse { err ->
            state.note("probe error: ${err.message}", Fg.BAD)
            ProbeResult(emptyList())
        }
        val snap = pipeline.ingest(result, now, probe.hostname, probe.platform)
        if (state.spec == null || now % 60_000 < 1_200) {
            state.spec = runCatching { probe.spec(now) }.getOrNull()
        }
        state.alertEngine.evaluate(snap, now)
        state.pushSample(snap, state.alertEngine.activeEvents())
        val r = rollup ?: return
        val nowSec = now / 1000
        for ((id, reading) in snap.readings) {
            if (reading.value != null) r.accept(id, nowSec, reading.value)
        }
    }

    private fun inputLoop(t: Terminal) {
        val decoder = KeyDecoder()
        val buf = ByteArray(1024)
        val input = t.input()
        while (running) {
            val n = try {
                input.read(buf)
            } catch (_: Throwable) {
                break
            }
            if (n < 0) break
            val presses = if (n == 0) decoder.flush() else decoder.feed(buf, n)
            for (p in presses) queue.offer(p)
        }
    }

    // ---------------------------------------------------------------- drawing

    private fun drawLoop(t: Terminal) {
        var frames = 0
        var lastSig = ""
        while (running) {
            val press = queue.poll(200, TimeUnit.MILLISECONDS)
            if (press != null && state.handle(press) == KeyResult.QUIT) break
            while (true) {
                val extra = queue.poll() ?: break
                if (state.handle(extra) == KeyResult.QUIT) {
                    running = false
                    break
                }
            }
            if (!running) break

            val (cols, rows) = size(t)
            val view = state.buildView(cols, rows, depth, System.currentTimeMillis())
            if (view.prompt == Prompt.NONE) refreshHistory(view)
            val sig = signature(view)
            // In frame-limited mode every draw counts, so `--frames` finishes on its own clock
            // instead of waiting for a change that may never come (a paused, unchanged screen).
            if (sig != lastSig || maxFrames > 0) {
                val palette = Palette(depth, view.dark)
                val frame = TuiRender.render(view).toFrame(palette)
                write(t, frame)
                lastSig = sig
                frames++
            }
            if (maxFrames > 0 && frames >= maxFrames) break
        }
        running = false
    }

    /** Everything that can change what the user sees. A stable signature means nothing to draw. */
    private fun signature(v: TuiView): String = buildString {
        append(v.cols).append('x').append(v.rows).append('|')
        append(v.screen).append('|').append(v.prompt).append('|')
        append(if (v.paused) 'p' else 'l').append('|')
        append(if (v.dark) 'd' else 'l').append('|')
        append(v.clock).append('|')
        append(v.rings["card.cpu"]?.size ?: 0).append('|')
        append(v.procRows.size).append(':').append(v.procSel).append(':').append(v.procScroll).append('|')
        append(v.procFilter).append('|').append(v.history?.points?.size ?: -1).append('|')
        append(v.alerts.size).append('|').append(v.message)
    }

    private fun write(t: Terminal, frame: String) {
        runCatching {
            val out = t.output()
            out.write(frame.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    // ---------------------------------------------------------------- history

    private fun refreshHistory(v: TuiView) {
        if (v.screen != TuiScreen.HISTORY || v.demo) return
        val now = System.currentTimeMillis()
        if (now - lastHistoryFetchMs < 1_000) return
        lastHistoryFetchMs = now
        val (tab, role) = TuiState.HISTORY_TABS[v.historyTab]
        val (key, label, kind) = tab
        val rangeSec = TuiState.HISTORY_RANGES[v.historyRangeIdx]
        try {
            // Ask the store for a resolution that keeps the window under ~400 points: history
            // is down-sampled, never stretched, and the screen prints which resolution it got.
            val resolutions = store.availableResolutions(key)
            val res = resolutions.filter { it >= rangeSec / 400 }.minOrNull()
                ?: resolutions.maxOrNull()
                ?: 60
            val points = store.readPoints(key, now / 1000 - rangeSec, now / 1000 + 5, res)
                .map { it.atSec to it.avg }
            state.history = HistoryView(
                key = key,
                label = label,
                kind = kind,
                role = role,
                points = points,
                rangeSec = rangeSec,
                res = res,
                min = points.minOfOrNull { it.second } ?: 0.0,
                avg = points.map { it.second }.average(),
                max = points.maxOfOrNull { it.second } ?: 0.0
            )
        } catch (_: Throwable) {
            // A missing store must not take the UI down; the screen says "no history yet".
        }
    }
}
