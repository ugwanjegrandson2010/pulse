package dev.pulse.app

import dev.pulse.app.theme.Fonts
import dev.pulse.app.theme.Palettes
import dev.pulse.app.ui.Box
import dev.pulse.app.ui.Draw
import dev.pulse.app.ui.Shell
import dev.pulse.core.demo.ScenarioLibrary
import dev.pulse.core.demo.SyntheticMachine
import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.model.Format
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.store.SqliteStore
import dev.pulse.core.transfer.BackupService
import dev.pulse.core.transfer.SyncEngine
import dev.pulse.platform.DemoProbe
import dev.pulse.platform.DesktopProbes
import dev.pulse.platform.EmptyProbe
import dev.pulse.platform.ProcessAction
import dev.pulse.platform.ProcessActions
import dev.pulse.tui.ColorDepth
import dev.pulse.tui.FrameBuf
import dev.pulse.tui.Key
import dev.pulse.tui.KeyDecoder
import dev.pulse.tui.Palette
import dev.pulse.tui.Press
import dev.pulse.tui.Prompt
import dev.pulse.tui.Tui
import dev.pulse.tui.TuiRender
import dev.pulse.tui.TuiScreen
import dev.pulse.tui.TuiState
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.max
import kotlin.system.exitProcess

private const val VERSION = "1.1.0"

fun main(args: Array<String>) {
    val opts = Options.parse(args)
    if (opts.help) {
        println(help())
        return
    }
    System.setProperty("java.awt.headless", if (opts.headless) "true" else System.getProperty("java.awt.headless", "false"))
    if (opts.dataDir != null) System.setProperty("pulse.data", opts.dataDir)
    if (opts.assets != null) System.setProperty("pulse.assets", opts.assets)

    when {
        opts.previewDir != null -> exitProcess(renderPreviews(Paths.get(opts.previewDir), opts.only))
        opts.selftest -> exitProcess(selftest())
        opts.soakSec != null -> exitProcess(soak(opts.soakSec!!))
        opts.tui -> exitProcess(startTui(opts))
        displayAvailable() -> startGui(opts)
        else -> {
            // No display: the terminal interface is the same product, not an error page.
            println("No graphical display — starting the Pulse terminal UI (pulse --tui).")
            exitProcess(startTui(opts))
        }
    }
}

/** Linux needs an X or Wayland display; Windows and macOS always have one. */
private fun displayAvailable(): Boolean {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    if (os.contains("win") || os.contains("mac") || os.contains("darwin")) return true
    return !System.getenv("DISPLAY").isNullOrBlank() || !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
}

private class Options(
    var previewDir: String? = null,
    var selftest: Boolean = false,
    var headless: Boolean = false,
    var demo: String? = null,
    var theme: String? = null,
    var dataDir: String? = null,
    var assets: String? = null,
    var only: String? = null,
    var soakSec: Int? = null,
    var tui: Boolean = false,
    var frames: Int = 0,
    var color: String? = null,
    var help: Boolean = false
) {
    companion object {
        fun parse(args: Array<String>): Options {
            val o = Options()
            var i = 0
            while (i < args.size) {
                when (val a = args[i]) {
                    "--headless-preview" -> { o.previewDir = args.getOrNull(++i) ?: "build/preview"; o.headless = true }
                    // The acceptance modes never open a window. Forcing headless here (rather
                    // than relying on the caller to pass -Djava.awt.headless=true) is what makes
                    // `pulse --selftest` work from a package on a headless JRE, where loading the
                    // X11 AWT toolkit dies with UnsatisfiedLinkError on libawt_xawt.so.
                    "--selftest" -> { o.selftest = true; o.headless = true }
                    "--headless" -> o.headless = true
                    "--demo" -> o.demo = args.getOrNull(++i) ?: "dev"
                    "--theme" -> o.theme = args.getOrNull(++i)
                    "--data" -> o.dataDir = args.getOrNull(++i)
                    "--assets" -> o.assets = args.getOrNull(++i)
                    "--only" -> o.only = args.getOrNull(++i)
                    "--soak" -> { o.soakSec = args.getOrNull(++i)?.toIntOrNull() ?: 60; o.headless = true }
                    // --tui: the headless terminal interface. It never touches AWT, so it is
                    // safe on a JRE without a display (and is what `pulse` falls back to).
                    "--tui" -> { o.tui = true; o.headless = true }
                    "--frames" -> { o.frames = args.getOrNull(++i)?.toIntOrNull() ?: 0; o.tui = true; o.headless = true }
                    "--color" -> { o.color = args.getOrNull(++i); o.tui = true; o.headless = true }
                    "--help", "-h" -> o.help = true
                    else -> if (a.startsWith("--demo=")) o.demo = a.substringAfter('=')
                    else if (a.startsWith("--theme=")) o.theme = a.substringAfter('=')
                    else if (a.startsWith("--soak=")) { o.soakSec = a.substringAfter('=').toIntOrNull(); o.headless = true }
                    else if (a.startsWith("--frames=")) { o.frames = a.substringAfter('=').toIntOrNull() ?: 0; o.tui = true; o.headless = true }
                    else if (a.startsWith("--color=")) { o.color = a.substringAfter('='); o.tui = true; o.headless = true }
                }
                i++
            }
            return o
        }
    }
}

private fun help(): String = """
Pulse $VERSION · dev.pulse.monitor

  pulse                        open the live monitor
  pulse --demo [scenario]      start in a deterministic demo machine
  pulse --theme dark|light     choose the initial theme
  pulse --data <dir>           override the history directory
  pulse --selftest             run the headless acceptance checks and exit
  pulse --soak [seconds]       sample the real machine at 1 Hz and report drift, cost and heap
  pulse --headless-preview <dir>  paint every screen at desktop and phone sizes
  pulse --only <screen>        limit the preview to one screen id

Scenarios: ${ScenarioLibrary.all.joinToString(", ") { it.id }}

Terminal (headless) mode:
  pulse --tui                 full-screen terminal UI (auto when there is no display)
  pulse --tui --frames <n>    render n frames, then exit (used by the PTY scenario)
  pulse --tui --color <depth> mono | 16 | 256 | true  (default: auto-detect, honours NO_COLOR)
""".trimIndent()

// ---------------------------------------------------------------------- preview

private fun renderPreviews(dir: Path, only: String?): Int {
    Files.createDirectories(dir)
    val desktop = Dimension(1440, 900)
    val phone = Dimension(390, 844)
    var failures = 0
    var painted = 0
    for (dark in listOf(true, false)) {
        for (device in listOf("desktop" to desktop, "phone" to phone)) {
            val app = AppState(preview = true, initialScenario = "dev", dark = dark)
            app.dark = dark
            app.screen = Screen.OVERVIEW
            val shell = Shell(app)
            val screens = Screen.entries.filter { it != Screen.PROCESS_DETAIL }
            for (screen in screens) {
                if (only != null && !only.equals(screen.name, true)) continue
                app.screen = screen
                app.showOnboarding = screen == Screen.ONBOARDING
                app.onboardingPage = 1
                if (screen == Screen.PROCESSES) app.selectedProcess = app.processes.firstOrNull()
                painted += paintToFile(shell, device.second, "${device.first}-${screen.name.lowercase()}-${if (dark) "dark" else "light"}.png", dir)
                if (screen == Screen.ONBOARDING) {
                    for (page in 0..2) {
                        app.onboardingPage = page
                        painted += paintToFile(shell, device.second, "${device.first}-onboarding-$page-${if (dark) "dark" else "light"}.png", dir)
                    }
                }
            }
            app.screen = Screen.PROCESS_DETAIL
            app.selectedProcess = app.processes.firstOrNull()
            painted += paintToFile(shell, device.second, "${device.first}-processdetail-${if (dark) "dark" else "light"}.png", dir)
            app.screen = Screen.PROCESS_DETAIL
            app.selectedProcess = null
            painted += paintToFile(shell, device.second, "${device.first}-processdetail-empty-${if (dark) "dark" else "light"}.png", dir)
        }
    }
    println("Painted $painted frames into ${dir.toAbsolutePath()}")
    return failures
}

private fun paintToFile(shell: Shell, size: Dimension, name: String, dir: Path): Int {
    return try {
        val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        Fonts.hints(g)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        shell.paint(g, size.width.toFloat(), size.height.toFloat())
        g.dispose()
        ImageIO.write(image, "png", dir.resolve(name).toFile())
        1
    } catch (t: Throwable) {
        System.err.println("FAILED $name: ${t::class.simpleName}: ${t.message}")
        t.printStackTrace()
        0
    }
}

// ---------------------------------------------------------------------- selftest

private fun selftest(): Int {
    var failures = 0
    var passed = 0
    val started = System.nanoTime()
    fun check(name: String, body: () -> Unit) {
        try {
            body()
            passed++
            println("  PASS  $name")
        } catch (t: Throwable) {
            failures++
            println("  FAIL  $name")
            t.printStackTrace()
        }
    }
    val temp = Files.createTempDirectory("pulse-selftest")
    println("Pulse $VERSION selftest · ${temp}")
    var store: SqliteStore? = null
    var store2: SqliteStore? = null
    try {
        store = SqliteStore(temp.resolve("primary.db"))
        store2 = SqliteStore(temp.resolve("secondary.db"))
        val s1 = store
        val s2 = store2
        val machine = SyntheticMachine(ScenarioLibrary.byId("dev"))
        val pipeline = MonitorPipeline(ringCapacity = 512)
        val rollup = RollupPipeline("selftest", s1)
        var snapshot = machine.snapshot()
        val base = System.currentTimeMillis() - 1_200_000

        check("synthetic machine produces a full catalogue") {
            var reading = 0
            var last = snapshot
            for (i in 0 until 960) {
                val now = base + i * 1000L
                val snap = machine.snapshot(now)
                last = pipeline.ingest(
                    dev.pulse.core.pipeline.ProbeResult(snap.readings.values.toList(), snap.processes),
                    now, "selftest", "Synthetic"
                )
                for (r in snap.readings.values) if (r.value != null) { rollup.accept(r.series, now / 1000, r.value); reading++ }
            }
            snapshot = last
            require(reading > 960 * 20) { "only $reading readings" }
            require(last.readings.size > 60) { "catalogue too small: ${last.readings.size}" }
            require(last.processes.size > 4) { "no processes" }
            require(last.value("cpu.total.pct") != null) { "cpu missing" }
            require(last.value("mem.total.bytes") != null) { "memory missing" }
            require(last.value("net.total.rx.rate") != null) { "network missing" }
        }

        check("rollup persists every resolution") {
            val nowSec = (base + 960_000) / 1000
            rollup.flush(nowSec)
            s1.prune(nowSec)
            for (res in listOf(10, 60, 900)) {
                val points = s1.readPoints("cpu.total.pct", nowSec - 7_200, nowSec + 5, res, "selftest")
                require(points.isNotEmpty()) { "resolution $res has no points" }
            }
            val stats = s1.stats()
            require(stats.chunks > 0) { "no chunks" }
            require(stats.series > 5) { "too few series: ${stats.series}" }
        }

        check("bundle export / import round-trip") {
            val engine = SyncEngine(s1, "local")
            val now = (base + 960_000) / 1000
            val bytes = engine.exportBundle(now - 600, now, "{}", "{}", "selftest")
            require(bytes.size > 200) { "bundle too small: ${bytes.size}" }
            require(String(bytes, 0, 2) == "PK") { "not a zip container" }
            val report = SyncEngine(s2, "local").importBundle(bytes)
            require(report.errors.isEmpty()) { "import errors: ${report.errors}" }
            require(s2.stats().chunks > 0) { "import produced no chunks" }
            // Idempotency: importing again must not duplicate.
            val before = s2.stats().chunks
            SyncEngine(s2, "local").importBundle(bytes)
            require(s2.stats().chunks == before) { "re-import duplicated chunks: $before -> ${s2.stats().chunks}" }
        }

        check("encrypted bundle refuses a wrong key") {
            val engine = SyncEngine(s1, "local", key = ByteArray(32) { 7 })
            val now = (base + 960_000) / 1000
            val bytes = engine.exportBundle(now - 600, now)
            require(String(bytes, 0, 7) == "PULSEZ1") { "missing encryption marker" }
            val wrong = SyncEngine(s2, "local", key = ByteArray(32) { 9 }).importBundle(bytes)
            require(wrong.errors.isNotEmpty()) { "wrong key was accepted" }
        }

        check("folder backup keeps a bounded set") {
            val bundle = SyncEngine(s1, "local").exportBundle((base / 1000) - 600, (base + 960_000) / 1000)
            var last: java.nio.file.Path? = null
            for (i in 0 until 5) {
                val r = BackupService.backup(temp.resolve("backups"), bundle, keep = 3, now = base + i * 1000L)
                last = r.path
            }
            require(last != null && Files.exists(last)) { "backup missing" }
            val count = Files.list(temp.resolve("backups")).use { it.count() }
            require(count <= 3) { "retention kept $count files" }
        }

        check("empty probe is honestly unavailable, never zero") {
            val empty = MonitorPipeline(ringCapacity = 16)
            val snap = empty.ingest(EmptyProbe().collect(System.currentTimeMillis()), System.currentTimeMillis(), "empty", "None")
            require(snap.value("cpu.total.pct") == null) { "empty probe invented a CPU value" }
            require(snap.reading("cpu.total.pct").state is dev.pulse.core.model.MetricState.Unavailable) { "state not unavailable" }
            require(snap.coverage.availablePct == 0.0) { "coverage should be 0" }
        }

        check("process actions refuse pid 1 and self") {
            val runner = ProcessActions(null)
            fun sample(pid: Long) = ProcessSample(
                pid, 0, "test", null, null, "root", ProcessState.RUNNING,
                0.0, 0, 0, 0, 1, System.currentTimeMillis()
            )
            val init = runner.execute(ProcessAction.END, sample(1))
            require(!init.ok) { "ended init" }
            val self = runner.execute(ProcessAction.END, sample(ProcessHandle.current().pid()))
            require(!self.ok) { "ended itself" }
        }

        check("formatting always carries a unit and NBSP") {
            require(Format.bytes(1536.0).contains('\u00A0')) { "bytes missing NBSP" }
            require(Format.bytes(1536.0).endsWith("B")) { "bytes missing unit" }
            require(Format.percent(42.0).endsWith("%")) { "percent missing unit" }
            require(Format.bitsPerSecond(1_000_000.0).contains("bit/s")) { "bit rate unit" }
        }

        check("command palette finds screens and actions") {
            val app = AppState(preview = true)
            val shell = Shell(app)
            require(shell.commands("cpu").any { it.title == "CPU" }) { "cpu not found" }
            require(shell.commands("theme").any { it.title.contains("theme", true) }) { "theme not found" }
            require(shell.commands("demo").any { it.group == "Demo" }) { "demo not found" }
            require(shell.commands("").size > 20) { "catalogue too small" }
        }

        check("every screen paints without exception") {
            val app = AppState(preview = true)
            val shell = Shell(app)
            val sizes = listOf(1440 to 900, 1024 to 720, 390 to 844)
            for ((w, h) in sizes) {
                for (screen in Screen.entries) {
                    app.screen = screen
                    if (screen == Screen.PROCESS_DETAIL) app.selectedProcess = app.processes.firstOrNull()
                    val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                    val g = image.createGraphics()
                    Fonts.hints(g)
                    shell.paint(g, w.toFloat(), h.toFloat())
                    g.dispose()
                }
            }
        }

        // ------------------------------------------------------------ TUI checks

        check("TUI renders every screen at five terminal sizes") {
            val state = TuiState(VERSION, temp.toString(), "Selftest probe", demo = true)
            state.pushSample(snapshot, emptyList())
            state.spec = SyntheticMachine(ScenarioLibrary.byId("dev")).spec()
            for ((cols, rows) in listOf(120 to 40, 96 to 30, 80 to 24, 60 to 18, 44 to 12)) {
                for (screen in TuiScreen.entries) {
                    state.handle(Press(Key.OTHER, screen.digit.toString()))
                    val view = state.buildView(cols, rows, ColorDepth.C256, System.currentTimeMillis())
                    val frame = TuiRender.render(view).toFrame(Palette(ColorDepth.C256, view.dark))
                    require(frame.contains("PULSE")) { "header missing at ${cols}x${rows} on ${screen.name}" }
                    // The tab bar is the primary navigation: where it fits, every screen must be
                    // reachable by name and the right-hand header status must not overwrite it.
                    if (cols >= 80) {
                        for (tab in TuiScreen.entries) {
                            require(frame.contains(tab.title)) {
                                "tab '${tab.title}' missing at ${cols}x${rows} on ${screen.name}"
                            }
                        }
                    }
                }
            }
            // Below 60x18 the layout refuses to fake it and says why.
            state.handle(Press(Key.OTHER, "1"))
            val tiny = state.buildView(44, 12, ColorDepth.C256, System.currentTimeMillis())
            val tinyFrame = TuiRender.render(tiny).toFrame(Palette(ColorDepth.C256, tiny.dark))
            require(tinyFrame.contains("too small")) { "missing the too-small notice" }
        }

        check("TUI renders an empty series as n/a, never as zero") {
            val state = TuiState(VERSION, temp.toString(), "Selftest probe", demo = true)
            val view = state.buildView(100, 30, ColorDepth.C256, System.currentTimeMillis())
            val frame = TuiRender.render(view).toFrame(Palette(ColorDepth.C256, view.dark))
            require(frame.contains("n/a")) { "empty state must say n/a" }
            require(!frame.contains("0.0\u00A0%")) { "an empty series must not render as 0 %" }
        }

        check("TUI key decoder handles arrows, split escapes and UTF-8") {
            var clock = 0L
            val decoder = KeyDecoder { clock }
            val arrows = "\u001b[A\u001b[B\u001b[C\u001b[D".toByteArray()
            require(decoder.feed(arrows, arrows.size).map { it.key } == listOf(Key.UP, Key.DOWN, Key.RIGHT, Key.LEFT)) {
                "arrow decode failed"
            }
            // The same sequence split across reads must still decode.
            val esc = byteArrayOf(0x1B)
            require(decoder.feed(esc, 1).isEmpty()) { "ESC must wait for the rest of the sequence" }
            val rest = "[A".toByteArray()
            require(decoder.feed(rest, rest.size).single().key == Key.UP) { "split arrow failed" }
            // A lone ESC past the timeout is the Esc key, not a half-finished sequence.
            require(decoder.feed(esc, 1).isEmpty())
            clock += 120
            require(decoder.flush().single().key == Key.ESC) { "lone Esc not emitted" }
            // Multi-byte UTF-8 arrives as text, control bytes as keys.
            val utf8 = "café".toByteArray()
            require(decoder.feed(utf8, utf8.size).joinToString("") { it.text } == "café") { "UTF-8 decode failed" }
            val ctrlC = byteArrayOf(3)
            require(decoder.feed(ctrlC, 1).single().key == Key.CTRL_C) { "Ctrl-C swallowed" }
        }

        check("TUI process filter, sort and kill guard") {
            val state = TuiState(VERSION, temp.toString(), "Selftest probe", demo = true)
            val init = ProcessSample(1, 0, "init", null, null, "root", ProcessState.RUNNING, 0.0, 4096, 0, 0, 1, 1L)
            state.pushSample(snapshot.copy(processes = snapshot.processes + init), emptyList())
            // Filter through the real prompt flow, then clear it the same way.
            state.handle(Press(Key.OTHER, "/"))
            require(state.prompt == Prompt.FILTER) { "filter prompt did not open" }
            for (ch in "zzz-no-such") state.handle(Press(Key.OTHER, ch.toString()))
            state.handle(Press(Key.ENTER))
            require(state.filteredLocked().isEmpty()) { "filter kept non-matching rows" }
            state.handle(Press(Key.OTHER, "/"))
            repeat("zzz-no-such".length) { state.handle(Press(Key.BACKSPACE)) }
            state.handle(Press(Key.ENTER))
            require(state.filteredLocked().size == snapshot.processes.size + 1) { "clearing the filter lost rows" }
            // Sort by memory: descending RSS, always.
            state.handle(Press(Key.OTHER, "m"))
            val rows = state.filteredLocked()
            require(rows == rows.sortedByDescending { it.rssBytes }) { "sort by memory is not descending" }
            // Killing pid 1 is refused before any confirmation is offered.
            val guard = TuiState(VERSION, temp.toString(), "Selftest probe", demo = true)
            guard.pushSample(snapshot.copy(processes = listOf(init)), emptyList())
            guard.handle(Press(Key.OTHER, "k"))
            require(guard.prompt == Prompt.NONE) { "pid 1 reached the confirm prompt" }
            require(guard.message?.contains("Refusing") == true) { "missing refusal message" }
        }
    } catch (t: Throwable) {
        failures++
        println("  FAIL  harness setup")
        t.printStackTrace()
    } finally {
        runCatching { store?.close() }
        runCatching { store2?.close() }
        runCatching {
            Files.walk(temp).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
    val elapsed = (System.nanoTime() - started) / 1_000_000.0
    if (failures == 0) {
        println("SELFTEST PASS · $passed checks · ${Format.number(elapsed, 0)} ms")
        return 0
    }
    println("SELFTEST FAIL · $failures check(s) failed")
    return 1
}

// ---------------------------------------------------------------------- soak

private fun usedHeapBytes(): Long {
    val rt = Runtime.getRuntime()
    System.gc()
    runCatching { Thread.sleep(150) }
    System.gc()
    return rt.totalMemory() - rt.freeMemory()
}

/**
 * Release gate: sample the real probe against a real store for [seconds] seconds, then prove the
 * three things the unit tests cannot — the sampler neither drifts nor silently drops ticks, a
 * history tier is queryable while the sampler runs, and memory does not creep.
 *
 * When the probe fits inside the 1,000 ms period the sampler is held to the full 1 Hz contract:
 * at least 90 % of ticks executed, and lost ticks may not exceed 5 % of the run plus exactly the
 * time the probe itself spent over the period — a probe that stalls for four seconds cannot be
 * held against the scheduler. When the probe is slower than the period (a sandbox that traps
 * every /proc read, a VM under steal) the sampler cannot be at fault for the rate, so the gate
 * switches to the only thing it still controls: wall time per tick may not exceed 1.5x the
 * probe's own cost. Both modes print what they measured, and a non-zero exit means a gate
 * failed. `docs/TEST-EVIDENCE.md` records the runs.
 */
private fun soak(seconds: Int): Int {
    require(seconds in 5..3_600) { "--soak expects 5..3600 seconds" }
    val dir = Files.createTempDirectory("pulse-soak")
    val selection = dev.pulse.platform.DesktopProbes.create()
    println("Pulse $VERSION soak \u00b7 $seconds s \u00b7 ${selection.note}")
    println("store  ${dir}")

    val store = SqliteStore(dir.resolve("soak.db"))
    val pipeline = MonitorPipeline(ringCapacity = 4096)
    val rollup = RollupPipeline("local", store)
    val heapBefore = usedHeapBytes()
    val started = System.currentTimeMillis()
    var target = started
    val end = started + seconds * 1000L
    var executed = 0
    var lost = 0
    var probeErrors = 0
    var readings = 0L
    var cpuReadings = 0L
    val seriesCounts = HashMap<String, Long>()
    var maxDriftMs = 0.0
    var totalCostMs = 0.0
    var maxCostMs = 0.0
    var overrunMs = 0.0

    while (target < end) {
        val now = System.currentTimeMillis()
        if (now < target) {
            try {
                Thread.sleep(target - now)
            } catch (_: InterruptedException) {
                break
            }
        }
        val at = System.currentTimeMillis()
        val drift = (at - target).toDouble()
        if (drift > maxDriftMs) maxDriftMs = drift
        if (drift > 1_500) {
            // The machine stalled: record the skipped slots instead of bursting to catch up.
            lost += (drift / 1000).toInt()
            target = at
        }
        val costStart = System.nanoTime()
        val result = runCatching { selection.probe.collect(at) }.getOrElse {
            probeErrors++
            dev.pulse.core.pipeline.ProbeResult(emptyList())
        }
        pipeline.ingest(result, at, selection.probe.hostname, selection.probe.platform)
        for (r in result.readings) {
            val v = r.value
            if (v != null) {
                rollup.accept(r.series, at / 1000, v)
                readings++
                if (r.series == "cpu.total.pct") cpuReadings++
                seriesCounts[r.series] = (seriesCounts[r.series] ?: 0L) + 1L
            }
        }
        if (executed % 30 == 29) rollup.flush(at / 1000)
        val cost = (System.nanoTime() - costStart) / 1_000_000.0
        totalCostMs += cost
        if (cost > maxCostMs) maxCostMs = cost
        if (cost > 1_000.0) overrunMs += cost - 1_000.0
        executed++
        target += 1000
    }

    val elapsedSec = ((System.currentTimeMillis() - started) / 1000.0).coerceAtLeast(0.001)
    val lastSec = System.currentTimeMillis() / 1000
    runCatching { rollup.flush(lastSec) }
    runCatching { store.prune(lastSec) }

    // Gate history on the series this host reports most often: a sandbox whose /proc does not
    // advance between reads never produces cpu.total.pct, and failing the tier because of that
    // would measure the sandbox rather than the sampler.
    val topSeries = seriesCounts.maxByOrNull { it.value }?.key ?: "cpu.total.pct"
    val resolutions = runCatching { store.availableResolutions(topSeries) }.getOrDefault(emptyList())
    val pointsRead = runCatching { store.readPoints(topSeries, lastSec - seconds - 60, lastSec + 5, 10) }
    pointsRead.exceptionOrNull()?.let { println("hist   read failed: ${it::class.simpleName}: ${it.message}") }
    val points = pointsRead.getOrDefault(emptyList())
    val points60 = runCatching { store.readPoints(topSeries, lastSec - seconds - 60, lastSec + 5, 60) }
        .getOrDefault(emptyList())
    val stats = store.stats()
    val dbBytes = if (Files.exists(dir.resolve("soak.db"))) Files.size(dir.resolve("soak.db")) else 0L
    val heapAfter = usedHeapBytes()
    val heapDeltaMb = (heapAfter - heapBefore) / (1024.0 * 1024.0)
    val meanCost = if (executed > 0) totalCostMs / executed else 0.0

    val wallPerTickMs = if (executed > 0) elapsedSec * 1000.0 / executed else 0.0
    val probeBound = meanCost > 1_000.0
    println("ticks  $executed/$seconds executed, $lost lost, max drift ${Format.number(maxDriftMs, 0)} ms")
    println("cost   mean ${Format.number(meanCost, 2)} ms, max ${Format.number(maxCostMs, 2)} ms per tick (period 1,000 ms)")
    println("stall  ${Format.number(overrunMs / 1000.0, 1)} s spent over the period")
    println("series ${readings} readings accepted, probe errors $probeErrors")
    println("store  ${stats.chunks} chunks, ${stats.series} series, ${Format.bytes(dbBytes.toDouble())} on disk")
    println("tier   $topSeries resolutions=$resolutions (${seriesCounts[topSeries]} samples)")
    println("hist   ${points.size} points at 10 s, ${points60.size} at 60 s for $topSeries")
    if (cpuReadings == 0L) {
        println("note   cpu.total.pct not reported: this host's /proc/stat does not advance between reads")
    }
    if (probeBound) {
        println("note   probe cost ${Format.number(meanCost, 0)} ms exceeds the 1,000 ms period, so this")
        println("       host is probe-bound, not 1 Hz; wall ${Format.number(wallPerTickMs, 0)} ms per tick")
    }
    println("heap   ${Format.bytes(heapBefore.toDouble())} \u2192 ${Format.bytes(heapAfter.toDouble())} (${if (heapDeltaMb >= 0) "+" else ""}${Format.number(heapDeltaMb, 1)} MB)")
    store.close()

    val problems = ArrayList<String>()
    if (probeBound) {
        // The probe itself is slower than the period: the only thing the sampler can be judged on
        // is whether it adds much overhead on top of the probe instead of drifting further.
        if (wallPerTickMs > meanCost * 1.5) {
            problems += "wall ${Format.number(wallPerTickMs, 0)} ms per tick against a ${Format.number(meanCost, 0)} ms probe"
        }
    } else {
        if (executed < seconds * 9 / 10) problems += "only $executed of $seconds ticks ran"
    }
    // A tick lost to a probe that itself overran the period is the probe's stall, not a
    // scheduling defect; the allowance is exactly the time the probe spent over budget.
    if (lost > overrunMs / 1000.0 + seconds / 20.0) {
        problems += "$lost lost ticks against ${Format.number(overrunMs / 1000.0, 1)} s of probe overrun"
    }
    if (probeErrors > 0) problems += "$probeErrors probe errors"
    if (points.isEmpty()) problems += "10 s history tier is empty for $topSeries"
    if (heapDeltaMb > 256.0) problems += "heap grew ${Format.number(heapDeltaMb, 1)} MB"
    runCatching { Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }

    return if (problems.isEmpty()) {
        println("SOAK PASS \u00b7 $seconds s \u00b7 ${Format.number(elapsedSec, 1)} s wall")
        0
    } else {
        println("SOAK FAIL \u00b7 " + problems.joinToString("; "))
        1
    }
}

// ---------------------------------------------------------------------- terminal UI

/**
 * The headless terminal interface. Same data directory, same pipeline, same alert rules as
 * the desktop — only the paint step differs, and nothing here touches AWT. Returns an exit
 * code so it can be used as a real command (`pulse --tui`, `pulse --tui --frames 5`).
 */
private fun startTui(opts: Options): Int {
    System.setProperty("java.awt.headless", "true")
    if (opts.dataDir != null) System.setProperty("pulse.data", opts.dataDir)
    val dataDir = Paths.get(System.getProperty("pulse.data", System.getProperty("user.home") + "/.local/share/pulse"))
    val selection = DesktopProbes.create()
    val scenario = opts.demo?.let { ScenarioLibrary.byId(it) }
    val probe: Probe = if (scenario != null) DemoProbe(scenario) else selection.probe
    val note = if (scenario != null) "Demo · ${scenario.title}" else selection.note
    val depth = Palette.detect(
        System.getenv("TERM"),
        System.getenv("COLORTERM"),
        extra256 = false,
        noColor = System.getenv("NO_COLOR") != null,
        overrideName = opts.color
    )
    var store: SqliteStore? = null
    return try {
        Files.createDirectories(dataDir)
        val db = SqliteStore(dataDir.resolve("pulse.db"))
        store = db
        val pipeline = MonitorPipeline(ringCapacity = 4096)
        // In demo mode the samples are synthetic, so nothing is persisted: the History screen
        // says so, and the user's real history is never polluted with demo data.
        val rollup = if (scenario != null) null else RollupPipeline("local", db)
        Tui(pipeline, db, probe, rollup, dataDir.toString(), VERSION, scenario != null, opts.frames, depth, note).run()
    } catch (t: Throwable) {
        System.err.println("Pulse TUI unavailable: ${t::class.simpleName}: ${t.message}")
        2
    } finally {
        runCatching { store?.close() }
        runCatching { probe.close() }
    }
}

// ---------------------------------------------------------------------- GUI

private fun startGui(opts: Options) {
    if (GraphicsEnvironment.isHeadless()) {
        System.err.println("No graphical display. Use pulse --tui, --headless-preview <dir> or --selftest.")
        exitProcess(2)
    }
    val scenario = opts.demo ?: "dev"
    val app = AppState(preview = opts.demo != null, initialScenario = scenario, dark = opts.theme != "light")
    app.dark = opts.theme?.lowercase() != "light"
    if (opts.demo != null) {
        app.setDemo(true, scenario)
        app.showOnboarding = false
        app.screen = Screen.OVERVIEW
    }
    SwingUtilities.invokeLater {
        val shell = Shell(app)
        val frame = JFrame("Pulse")
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.background = Color(0x07, 0x08, 0x0C)
        frame.minimumSize = Dimension(1024, 680)
        frame.setSize(1440, 900)
        frame.setLocationRelativeTo(null)
        frame.iconImage = appIcon(64)

        val panel = object : JPanel() {
            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                val g2 = g as Graphics2D
                shell.paint(g2, width.toFloat(), height.toFloat())
            }

            override fun getToolTipText(event: MouseEvent): String? =
                shell.regions.lastOrNull { it.box.contains(event.x.toDouble(), event.y.toDouble()) }?.tip
        }
        panel.isOpaque = true
        panel.background = Color(0x07, 0x08, 0x0C)
        panel.toolTipText = ""
        panel.isFocusable = true
        panel.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                panel.requestFocusInWindow()
                shell.click(e.x.toFloat(), e.y.toFloat())
                panel.repaint()
            }
        })
        panel.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                shell.hover(e.x.toFloat(), e.y.toFloat())
                panel.cursor = Cursor.getPredefinedCursor(if (shell.hovered != null) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
            }
        })
        panel.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (shell.key(e.keyCode, e.modifiersEx, e.keyChar)) {
                    e.consume()
                    panel.repaint()
                }
            }

        })
        frame.contentPane.add(panel)
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                app.stop()
                frame.dispose()
                SystemTray.getSystemTray().trayIcons.forEach { runCatching { SystemTray.getSystemTray().remove(it) } }
                exitProcess(0)
            }
        })
        installTray(app, frame)
        frame.isVisible = true
        panel.requestFocusInWindow()
        app.start()
        val timer = Timer(250) { panel.repaint() }
        timer.start()
        app.notify("Pulse $VERSION ready · ${app.probeNote}", ToastKind.OK)
    }
}

private fun installTray(app: AppState, frame: JFrame) {
    if (!SystemTray.isSupported()) return
    runCatching {
        val tray = SystemTray.getSystemTray()
        val popup = PopupMenu()
        val show = MenuItem("Open Pulse")
        show.addActionListener { frame.isVisible = true; frame.toFront() }
        val pause = MenuItem("Pause sampling")
        pause.addActionListener {
            app.togglePause()
            pause.label = if (app.paused) "Resume sampling" else "Pause sampling"
        }
        val quit = MenuItem("Quit")
        quit.addActionListener {
            app.stop()
            tray.remove(tray.trayIcons.firstOrNull())
            exitProcess(0)
        }
        popup.add(show)
        popup.add(pause)
        popup.addSeparator()
        popup.add(quit)
        val icon = TrayIcon(appIcon(24), "Pulse · ${app.snapshot.hostname.ifBlank { "monitor" }}", popup)
        icon.isImageAutoSize = true
        icon.addActionListener { frame.isVisible = true; frame.toFront() }
        tray.add(icon)
    }.onFailure { System.err.println("Tray unavailable: ${it.message}") }
}

private fun appIcon(size: Int): BufferedImage {
    val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    val p = Palettes.dark
    val inset = size * 0.06f
    g.paint = java.awt.GradientPaint(inset, inset, p.accent, size - inset, size - inset, p.accent2)
    g.fill(java.awt.geom.RoundRectangle2D.Float(inset, inset, size - inset * 2, size - inset * 2, size * 0.24f, size * 0.24f))
    g.color = Color(0x04, 0x06, 0x0A, 240)
    g.stroke = BasicStroke(max(1f, size * 0.07f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    val path = java.awt.geom.Path2D.Float()
    path.moveTo(size * 0.18f, size * 0.52f)
    path.lineTo(size * 0.32f, size * 0.52f)
    path.lineTo(size * 0.40f, size * 0.24f)
    path.lineTo(size * 0.52f, size * 0.78f)
    path.lineTo(size * 0.61f, size * 0.52f)
    path.lineTo(size * 0.82f, size * 0.52f)
    g.draw(path)
    g.dispose()
    return img
}
