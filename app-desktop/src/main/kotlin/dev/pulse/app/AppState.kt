package dev.pulse.app

import dev.pulse.app.theme.Palette
import dev.pulse.app.theme.Palettes
import dev.pulse.core.alerts.AlertEngine
import dev.pulse.core.alerts.AlertEvent
import dev.pulse.core.alerts.AlertRule
import dev.pulse.core.alerts.Comparator
import dev.pulse.core.alerts.Severity
import dev.pulse.core.demo.DemoScenario
import dev.pulse.core.demo.ScenarioLibrary
import dev.pulse.core.demo.SyntheticMachine
import dev.pulse.core.insights.Insight
import dev.pulse.core.insights.InsightEngine
import dev.pulse.core.metrics.RollupPipeline
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.ProcessState
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import dev.pulse.core.pipeline.MonitorPipeline
import dev.pulse.core.pipeline.Probe
import dev.pulse.core.store.ActionRow
import dev.pulse.core.store.SqliteStore
import dev.pulse.core.transfer.BackupService
import dev.pulse.core.transfer.BundleCodec
import dev.pulse.core.transfer.FolderRemote
import dev.pulse.core.transfer.RemoteStore
import dev.pulse.core.transfer.SyncEngine
import dev.pulse.core.transfer.SyncReport
import dev.pulse.platform.DemoProbe
import dev.pulse.platform.DesktopProbes
import dev.pulse.platform.ProcessAction
import dev.pulse.platform.ProcessActions
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

enum class Screen(val title: String, val short: String) {
    ONBOARDING("Welcome", "Welcome"),
    OVERVIEW("Overview", "Overview"),
    CPU("CPU", "CPU"),
    MEMORY("Memory", "Memory"),
    GPU("GPU", "GPU"),
    STORAGE("Storage", "Storage"),
    NETWORK("Network", "Network"),
    PROCESSES("Processes", "Processes"),
    PROCESS_DETAIL("Process detail", "Process"),
    SPECS("Specifications", "Specs"),
    HISTORY("History", "History"),
    INSIGHTS("Insights", "Insights"),
    ALERTS("Alerts", "Alerts"),
    SETTINGS("Settings", "Settings"),
    DATA("Data & Sync", "Data"),
    DIAGNOSTICS("Diagnostics", "Diagnostics"),
    TRAY("Menu bar & HUD", "HUD")
}

data class Toast(val message: String, val kind: ToastKind = ToastKind.INFO, val atMs: Long = System.currentTimeMillis())

enum class ToastKind { INFO, OK, WARN, ERROR }

data class ActionItem(val atMs: Long, val label: String, val detail: String, val ok: Boolean, val elevated: Boolean = false)

/**
 * Owns the sampling thread, the store, the alert engine and every piece of UI state. Screens only
 * read immutable [LiveState] snapshots, so a slow paint never blocks the sampler.
 */
class AppState(
    val preview: Boolean = false,
    initialScenario: String = "dev",
    dark: Boolean = true
) {

    val dataDir: Path = Paths.get(System.getProperty("pulse.data", System.getProperty("user.home") + "/.local/share/pulse"))

    @Volatile var dark: Boolean = dark
    val palette: Palette get() = Palettes.of(dark)

    @Volatile var screen: Screen = if (preview) Screen.OVERVIEW else Screen.ONBOARDING
    @Volatile var previousScreen: Screen = Screen.OVERVIEW
    @Volatile var showOnboarding: Boolean = !preview
    @Volatile var onboardingPage: Int = 0

    @Volatile var snapshot: Snapshot = Snapshot.empty()
    @Volatile var spec: SystemSpec? = null
    @Volatile var insights: List<Insight> = emptyList()
    @Volatile var activeAlerts: List<AlertEvent> = emptyList()
    @Volatile var alertHistory: List<AlertEvent> = emptyList()
    @Volatile var demoMode: Boolean = preview
    @Volatile var paused: Boolean = false
    @Volatile var sampleMs: Long = 1000
    @Volatile var selectedProcess: ProcessSample? = null
    @Volatile var processFilter: String = ""
    @Volatile var processSort: ProcessSort = ProcessSort.CPU
    @Volatile var processSortDesc: Boolean = true
    @Volatile var historyRangeSec: Long = 3600
    @Volatile var toast: Toast? = null
    @Volatile var probeNote: String = "starting"
    @Volatile var lastTickCostMs: Double = 0.0
    @Volatile var coveragePct: Double = 0.0
    @Volatile var compactDensity: Boolean = false
    @Volatile var showHud: Boolean = true
    @Volatile var commandPalette: Boolean = false
    @Volatile var commandQuery: String = ""
    @Volatile var commandIndex: Int = 0
    @Volatile var hoveredSeries: String? = null
    @Volatile var crosshairX: Float? = null
    @Volatile var syncStatus: String = "Not configured"
    @Volatile var backupPath: String = ""
    @Volatile var remoteKind: String = "Folder"
    @Volatile var remoteUrl: String = ""
    @Volatile var remoteUser: String = ""
    @Volatile var lastSyncReport: SyncReport? = null
    @Volatile var actions: List<ActionItem> = emptyList()
    @Volatile var alertsEnabled: Boolean = true

    var scenario: DemoScenario = ScenarioLibrary.byId(initialScenario)
        private set
    private var machine: SyntheticMachine? = if (preview) SyntheticMachine(scenario) else null

    val probe: Probe
    val pipeline = MonitorPipeline(ringCapacity = 4096)
    private var actionsRunner: ProcessActions = ProcessActions(null)
    private var store: SqliteStore? = null
    private var rollup: RollupPipeline? = null
    private val alertEngine = AlertEngine(defaultRules())
    private val sampler = AtomicBoolean(false)
    private var samplerThread: Thread? = null

    init {
        val selection = DesktopProbes.create()
        probe = if (preview) DemoProbe(scenario) else selection.probe
        probeNote = if (preview) "Demo · ${scenario.title}" else selection.note
        if (!preview) {
            try {
                Files.createDirectories(dataDir)
                val db = SqliteStore(dataDir.resolve("pulse.db"))
                store = db
                rollup = RollupPipeline("local", db)
                actionsRunner = ProcessActions(db)
                loadSettings()
            } catch (e: Exception) {
                toast = Toast("History store unavailable: ${e.message}", ToastKind.WARN)
            }
        }
        // One warm snapshot so the first frame is never empty.
        tickOnce()
    }

    private fun loadSettings() {
        val s = store ?: return
        dark = s.getSetting("theme", if (dark) "dark" else "light") == "dark"
        compactDensity = s.getSetting("density", "comfortable") == "compact"
        sampleMs = s.getSetting("sample_ms", "1000")?.toLongOrNull()?.coerceIn(500, 5000) ?: 1000
        alertsEnabled = s.getSetting("alerts_enabled", "true") != "false"
        backupPath = s.getSetting("backup_path", dataDir.resolve("backups").toString()) ?: ""
        remoteKind = s.getSetting("remote_kind", "Folder") ?: "Folder"
        remoteUrl = s.getSetting("remote_url", "") ?: ""
        remoteUser = s.getSetting("remote_user", "") ?: ""
        showHud = s.getSetting("hud", "true") != "false"
    }

    private fun save(key: String, value: String) {
        runCatching { store?.putSetting(key, value) }
    }

    // ---------------------------------------------------------------- sampling

    fun start() {
        if (sampler.getAndSet(true)) return
        samplerThread = Thread({
            var lastUi = 0L
            var lastFlush = System.currentTimeMillis()
            while (sampler.get()) {
                val started = System.nanoTime()
                if (!paused) tickOnce()
                lastTickCostMs = (System.nanoTime() - started) / 1_000_000.0
                lastUi = System.currentTimeMillis()
                // Persist every minute so History is readable during the session and survives a
                // crash; flushing only on shutdown would leave the store empty until an exit.
                if (lastUi - lastFlush >= 60_000) {
                    runCatching { rollup?.flush(lastUi / 1000) }
                    lastFlush = lastUi
                }
                try {
                    Thread.sleep(sampleMs.coerceAtLeast(500))
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "pulse-sampler").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    fun stop() {
        sampler.set(false)
        samplerThread?.interrupt()
        runCatching { rollup?.flush(System.currentTimeMillis() / 1000) }
        runCatching { store?.close() }
    }

    @Synchronized
    fun tickOnce() {
        val now = System.currentTimeMillis()
        val demo = machine
        val result = if (demo != null) {
            val snap = demo.snapshot(now)
            dev.pulse.core.pipeline.ProbeResult(snap.readings.values.toList(), snap.processes)
        } else {
            runCatching { probe.collect(now) }.getOrElse { e ->
                toast = Toast("Probe error: ${e.message}", ToastKind.ERROR)
                dev.pulse.core.pipeline.ProbeResult(emptyList())
            }
        }
        val snap = pipeline.ingest(result, now, probe.hostname, probe.platform)
        snapshot = snap
        coveragePct = snap.coverage.availablePct
        if (spec == null || now % 60_000 < 1_200) {
            spec = demo?.spec() ?: runCatching { probe.spec(now) }.getOrNull()
        }
        if (alertsEnabled) {
            val changed = alertEngine.evaluate(snap, now)
            if (changed.isNotEmpty()) {
                activeAlerts = changed.filter { it.active }
                alertHistory = (changed + alertHistory).take(40)
            }
        }
        insights = InsightEngine.generate(snap)
        val r = rollup
        if (r != null && !paused) {
            val nowSec = now / 1000
            for ((id, reading) in snap.readings) {
                if (reading.value != null) r.accept(id, nowSec, reading.value)
            }
        }
    }

    /** Coarse 120-point arrays for sparklines, oldest first. */
    /**
     * Series aliases such as `net.rx.rate` are not always emitted verbatim. A probe may report one
     * aggregate (`net.total.rx.rate`) or one counter per interface. Resolving here keeps every
     * screen honest: the same alias yields the same number, and an absent series stays absent
     * instead of collapsing to a fabricated zero.
     */
    fun resolveSeries(series: String): String? {
        if (snapshot.value(series) != null) return series
        return aggregateKeys(series).firstOrNull()
    }

    private fun aggregateKeys(series: String): List<String> {
        val parts = series.trim('.').split('.')
        if (parts.size < 2) return emptyList()
        val family = parts.first()
        val tail = "." + parts.takeLast(2).joinToString(".")
        val keys = snapshot.readings.keys.filter {
            it.startsWith("$family.") && it.endsWith(tail) && snapshot.value(it) != null
        }
        if (keys.isEmpty()) return emptyList()
        if (family == "net") {
            val total = keys.firstOrNull { it.startsWith("net.total.") }
            if (total != null) return listOf(total)
            // Sum physical interfaces; loopback is not user traffic and would double-count idle.
            val physical = keys.filterNot { it.startsWith("net.lo.") }
            return physical.ifEmpty { keys }
        }
        // Disk partitions share the parent's counters: prefer the shortest whole-device key.
        return keys.minByOrNull { it.length }?.let { listOf(it) } ?: emptyList()
    }

    private fun historyOf(series: String, seconds: Long, points: Int): FloatArray {
        val demo = machine
        if (demo != null) {
            val nowSec = System.currentTimeMillis() / 1000
            val hist = demo.history(series, nowSec - seconds, nowSec, points)
            return FloatArray(points) { i -> hist.getOrNull(i)?.avg?.toFloat() ?: Float.NaN }
        }
        val now = System.currentTimeMillis()
        val hist = pipeline.history(series, now - seconds * 1000).downsample(points)
        // The ring holds only what this process has seen; pad on the left so time still flows.
        val offset = (points - hist.size).coerceAtLeast(0)
        return FloatArray(points) { i ->
            if (i < offset) Float.NaN else hist.getOrNull(i - offset)?.value?.toFloat() ?: Float.NaN
        }
    }

    fun spark(series: String, points: Int = 48): FloatArray = seriesHistory(series, 60, points)

    fun seriesHistory(series: String, seconds: Long = 60, points: Int = 120): FloatArray {
        val keys = aggregateKeys(series)
        if (keys.size > 1) {
            val sum = FloatArray(points) { 0f }
            val present = BooleanArray(points)
            for (key in keys) {
                val part = historyOf(key, seconds, points)
                for (i in 0 until points) {
                    if (part[i].isFinite()) {
                        sum[i] += part[i]
                        present[i] = true
                    }
                }
            }
            return FloatArray(points) { if (present[it]) sum[it] else Float.NaN }
        }
        return historyOf(keys.firstOrNull() ?: series, seconds, points)
    }

    fun storeHistory(series: String, seconds: Long, points: Int = 180): FloatArray {
        val keys = aggregateKeys(series)
        // Summed interfaces cannot be read as one stored key; the live ring is the honest source.
        if (keys.size > 1) return seriesHistory(series, seconds, points)
        val key = keys.firstOrNull() ?: series
        val s = store ?: return seriesHistory(key, seconds, points)
        val nowSec = System.currentTimeMillis() / 1000
        val buckets = runCatching { s.readPoints(key, nowSec - seconds, nowSec, s.bestResolution(seconds)) }.getOrDefault(emptyList())
        if (buckets.isEmpty()) return seriesHistory(key, seconds, points)
        return FloatArray(points) { i ->
            val at = nowSec - seconds + seconds * i / (points - 1).coerceAtLeast(1)
            buckets.minByOrNull { kotlin.math.abs(it.atSec - at) }?.avg?.toFloat() ?: Float.NaN
        }
    }

    // ---------------------------------------------------------------- actions

    fun navigate(target: Screen) {
        if (target != Screen.PROCESS_DETAIL) previousScreen = screen
        screen = target
    }

    fun openProcess(p: ProcessSample) {
        selectedProcess = p
        navigate(Screen.PROCESS_DETAIL)
    }

    fun back() {
        screen = if (previousScreen == Screen.PROCESS_DETAIL) Screen.PROCESSES else previousScreen
    }

    fun toggleTheme() {
        dark = !dark
        save("theme", if (dark) "dark" else "light")
    }

    fun togglePause() {
        paused = !paused
        toast = Toast(if (paused) "Sampling paused" else "Sampling resumed", ToastKind.INFO)
    }

    fun setDensity(compact: Boolean) {
        compactDensity = compact
        save("density", if (compact) "compact" else "comfortable")
    }

    fun setSamplingInterval(value: Long) {
        sampleMs = value.coerceIn(500, 5000)
        save("sample_ms", sampleMs.toString())
    }

    fun setDemo(enabled: Boolean, id: String = scenario.id) {
        demoMode = enabled
        if (enabled) {
            scenario = ScenarioLibrary.byId(id)
            machine = SyntheticMachine(scenario)
            probeNote = "Demo · ${scenario.title}"
        } else {
            machine = null
            probeNote = "Live · ${probe.platform}"
        }
        toast = Toast(if (enabled) "Demo mode: ${scenario.title}" else "Live sampling", ToastKind.INFO)
        tickOnce()
    }

    fun pickScenario(id: String) {
        scenario = ScenarioLibrary.byId(id)
        machine = SyntheticMachine(scenario)
        demoMode = true
        probeNote = "Demo · ${scenario.title}"
        tickOnce()
    }

    fun runProcessAction(action: ProcessAction, sample: ProcessSample) {
        val result = if (preview) {
            dev.pulse.platform.ActionResult(true, "${action.label} simulated in demo mode")
        } else {
            actionsRunner.execute(action, sample)
        }
        val item = ActionItem(System.currentTimeMillis(), "${action.label} · ${sample.displayName}", result.message, result.ok, result.elevated)
        actions = (listOf(item) + actions).take(30)
        toast = Toast(
            if (result.ok) result.message else result.message + if (result.needsElevation) " · needs elevated access" else "",
            if (result.ok) ToastKind.OK else ToastKind.ERROR
        )
        if (result.ok && (action == ProcessAction.END || action == ProcessAction.SUSPEND)) {
            actions = actions
        }
        tickOnce()
    }

    fun dismissToast() { toast = null }

    fun notify(message: String, kind: ToastKind = ToastKind.INFO) {
        toast = Toast(message, kind)
    }

    // ---------------------------------------------------------------- persistence / sync

    fun backupNow(): String {
        val s = store ?: return "History store is not available"
        val out = Paths.get(backupPath.ifBlank { dataDir.resolve("backups").toString() })
        return runCatching {
            val now = System.currentTimeMillis() / 1000
            val bundle = SyncEngine(s, "local").exportBundle(now - 7 * 86_400, now)
            val result = BackupService.backup(out, bundle, keep = 7)
            backupPath = out.toString()
            save("backup_path", backupPath)
            store?.logAction(0, 0, "backup", "backup", "wrote ${result.path.fileName}", false)
            "Backup written: ${result.path.fileName} (${dev.pulse.core.model.Format.bytes(result.bytes.toDouble())})"
        }.getOrElse { "Backup failed: ${it.message}" }
    }

    fun exportBundle(days: Long = 7): String {
        val s = store ?: return "History store is not available"
        return runCatching {
            val engine = SyncEngine(s, "local")
            val now = System.currentTimeMillis() / 1000
            val bytes = engine.exportBundle(now - days * 86_400, now)
            val dir = dataDir.resolve("exports")
            Files.createDirectories(dir)
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
            val file = dir.resolve("pulse-$stamp.pulsez")
            Files.write(file, bytes)
            "Exported ${dev.pulse.core.model.Format.bytes(bytes.size.toDouble())} to ${file.fileName}"
        }.getOrElse { "Export failed: ${it.message}" }
    }

    fun syncNow(): String {
        val s = store ?: return "History store is not available"
        val root = remoteUrl.ifBlank { dataDir.resolve("remote").toString() }
        return runCatching {
            Files.createDirectories(Paths.get(root))
            val remote: RemoteStore = FolderRemote(Paths.get(root))
            val engine = SyncEngine(s, "local")
            val report = engine.sync(remote, days = 7)
            lastSyncReport = report
            syncStatus = "Last sync ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))} · ${report.pushed} up / ${report.pulled} down"
            "Sync complete: ${report.pushed} uploaded, ${report.pulled} downloaded"
        }.getOrElse {
            syncStatus = "Sync failed"
            "Sync failed: ${it.message}"
        }
    }

    fun recentActions(): List<ActionRow> = runCatching { store?.recentActions(12) }.getOrNull() ?: emptyList()

    fun statsLabel(): String = runCatching {
        store?.stats()?.let { "${it.chunks} chunks · ${it.series} series · ${dev.pulse.core.model.Format.bytes(it.bytes.toDouble())}" }
    }.getOrNull() ?: "no local store"

    // ---------------------------------------------------------------- convenience

    val processes: List<ProcessSample>
        get() {
            var list = snapshot.processes
            val q = processFilter.trim()
            if (q.isNotEmpty()) list = list.filter { it.displayName.contains(q, true) || it.pid.toString() == q || it.user?.contains(q, true) == true }
            list = when (processSort) {
                ProcessSort.CPU -> list.sortedBy { it.cpuPct }
                ProcessSort.MEMORY -> list.sortedBy { it.rssBytes }
                ProcessSort.NAME -> list.sortedBy { it.displayName.lowercase() }
                ProcessSort.PID -> list.sortedBy { it.pid }
                ProcessSort.DISK -> list.sortedBy { it.readBytesPerSec + it.writeBytesPerSec }
                ProcessSort.STATE -> list.sortedBy { it.state.ordinal }
            }
            return if (processSortDesc) list.reversed() else list
        }

    val cores: Int
        get() {
            val n = snapshot.readings.keys.count { it.startsWith("cpu.core.") && it.endsWith(".pct") }
            return if (n > 0) n else Runtime.getRuntime().availableProcessors()
        }

    fun coreValues(): FloatArray {
        val out = FloatArray(cores)
        for (i in out.indices) out[i] = (snapshot.value("cpu.core.$i.pct") ?: Double.NaN).toFloat()
        return out
    }

    fun processHistory(p: ProcessSample, points: Int = 60): FloatArray {
        val demo = machine
        if (demo != null) {
            val nowSec = System.currentTimeMillis() / 1000
            val hist = demo.history("proc.${p.displayName}.cpu", nowSec - 60, nowSec, points)
            return FloatArray(points) { i -> hist.getOrNull(i)?.avg?.toFloat() ?: (p.cpuPct * (0.7 + 0.3 * kotlin.math.sin(i / 4.0))).toFloat() }
        }
        // Without a per-process time series in the store, show the current level as a flat line
        // with an explicit note in the detail sheet. Never fabricate a trend.
        return FloatArray(points) { p.cpuPct.toFloat() }
    }

    companion object {
        fun defaultRules(): List<AlertRule> = listOf(
            AlertRule(1, "cpu.total.pct", "CPU above 90 %", Comparator.GT, 90.0, clearThreshold = 80.0, forSec = 5, clearSec = 20, severity = Severity.WARN),
            AlertRule(2, "mem.pressure.pct", "Memory pressure above 40 %", Comparator.GT, 40.0, clearThreshold = 30.0, forSec = 5, clearSec = 30, severity = Severity.WARN),
            AlertRule(3, "cpu.temp.pkg.c", "CPU temperature above 90 °C", Comparator.GT, 90.0, clearThreshold = 84.0, forSec = 3, clearSec = 30, severity = Severity.CRITICAL),
            AlertRule(4, "power.battery.pct", "Battery below 15 %", Comparator.LT, 15.0, clearThreshold = 20.0, forSec = 5, clearSec = 60, severity = Severity.WARN),
            AlertRule(5, "vol.root.used.pct", "Root volume above 90 %", Comparator.GT, 90.0, clearThreshold = 85.0, forSec = 5, clearSec = 60, severity = Severity.WARN)
        )
    }
}

enum class ProcessSort(val label: String) {
    CPU("CPU"), MEMORY("Memory"), NAME("Name"), PID("PID"), DISK("Disk"), STATE("State")
}

/** Palette used by the preview renderer before a full AppState exists. */
fun previewPalette(dark: Boolean): Palette = Palettes.of(dark)
