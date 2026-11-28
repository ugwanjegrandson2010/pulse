package dev.pulse.tui

import dev.pulse.core.alerts.AlertEvent
import dev.pulse.core.alerts.AlertEngine
import dev.pulse.core.alerts.defaultAlertRules
import dev.pulse.core.model.Format
import dev.pulse.core.model.ProcessSample
import dev.pulse.core.model.Snapshot
import dev.pulse.core.model.SystemSpec
import dev.pulse.platform.ProcessAction
import dev.pulse.platform.ProcessActions
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

enum class TuiScreen(val digit: Char, val title: String) {
    OVERVIEW('1', "Overview"),
    METRICS('2', "Metrics"),
    PROCESSES('3', "Processes"),
    HARDWARE('4', "Hardware"),
    HISTORY('5', "History"),
    HELP('6', "Help");
}

enum class ColorDepth { MONO, C16, C256, TRUE }

enum class VKind { PCT, BYTES, BPS, CELSIUS, COUNT }

/** A metric Pulse can chart: how to fill, scale and format it. */
data class MetricMeta(val key: String, val label: String, val kind: VKind, val role: Fg = Fg.ACCENT)

enum class Prompt { NONE, FILTER, CONFIRM_KILL }

enum class KeyResult { NONE, REDRAW, QUIT }

data class HistoryView(
    val key: String,
    val label: String,
    val kind: VKind,
    val role: Fg,
    val points: List<Pair<Long, Double>>, // epoch seconds → value
    val rangeSec: Long,
    val res: Int,
    val min: Double,
    val avg: Double,
    val max: Double
)

/** Immutable frame input. Built by [TuiState.buildView]; rendered by [TuiRender]. */
data class TuiView(
    val cols: Int,
    val rows: Int,
    val depth: ColorDepth,
    val dark: Boolean,
    val screen: TuiScreen,
    val version: String,
    val hostname: String,
    val platform: String,
    val probeNote: String,
    val uptimeLabel: String,
    val clock: String,
    val dataDir: String,
    val demo: Boolean,
    val paused: Boolean,
    val intervalMs: Long,
    val snapshot: Snapshot,
    val spec: SystemSpec?,
    val rings: Map<String, List<Double?>>,
    val procRows: List<ProcessSample>,
    val procSel: Int,
    val procScroll: Int,
    val procFilter: String,
    val sortLabel: String,
    val sortDesc: Boolean,
    val hwLines: List<Pair<String, String>>, // header tag "##title" or "label|value"
    val hwScroll: Int,
    val history: HistoryView?,
    val historyTab: Int,
    val historyRangeIdx: Int,
    val prompt: Prompt,
    val promptText: String,
    val confirmTarget: ProcessSample?,
    val message: String?,
    val messageFg: Fg,
    val alerts: List<AlertEvent>,
    val terminalTooSmall: Boolean
)

/**
 * Owns everything mutable: the live snapshot, the ring buffers the graphs draw from, and the
 * UI state (selection, filter, prompts). The sampler thread writes sample data; the input
 * thread writes UI fields — both funnel through synchronized methods, and readers get immutable
 * [TuiView] snapshots. Rendering never blocks sampling and vice versa.
 */
class TuiState(
    val version: String,
    val dataDir: String,
    val probeNote: String,
    val demo: Boolean,
    private val processActions: ProcessActions = ProcessActions(null)
) {

    companion object {
        const val RING_CAP = 900

        /** Ring keys pushed every tick, in metrics-screen priority order. */
        val METRIC_KEYS = listOf(
            MetricMeta("cpu.total.pct", "CPU", VKind.PCT, Fg.ACCENT),
            MetricMeta("mem.pressure.pct", "Memory pressure", VKind.PCT, Fg.ACCENT2),
            MetricMeta("net.total.rx.rate", "Network receive", VKind.BPS, Fg.OK),
            MetricMeta("net.total.tx.rate", "Network transmit", VKind.BPS, Fg.OK),
            MetricMeta("cpu.temp.pkg.c", "CPU temperature", VKind.CELSIUS, Fg.WARN),
            MetricMeta("cpu.iowait.pct", "I/O wait", VKind.PCT, Fg.ACCENT),
            MetricMeta("vol.root.used.pct", "Root volume used", VKind.PCT, Fg.WARN),
            MetricMeta("mem.used.bytes", "Memory in use", VKind.BYTES, Fg.ACCENT2)
        )

        /** Overview cards: ring key → (title, scale, role). */
        val CARDS = listOf(
            Triple("card.cpu", "CPU", 100.0) to Fg.ACCENT,
            Triple("card.mem", "Memory", 100.0) to Fg.ACCENT2,
            Triple("card.net", "Network I/O", -1.0) to Fg.OK,
            Triple("card.disk", "Root volume", 100.0) to Fg.WARN
        )

        /** History screen tabs: ring keys the store keeps at rollup resolution. */
        val HISTORY_TABS = listOf(
            Triple("cpu.total.pct", "CPU", VKind.PCT) to Fg.ACCENT,
            Triple("mem.used.bytes", "Memory", VKind.BYTES) to Fg.ACCENT2,
            Triple("net.total.rx.rate", "Network in", VKind.BPS) to Fg.OK,
            Triple("vol.root.used.pct", "Root volume", VKind.PCT) to Fg.WARN
        )
        val HISTORY_RANGES = listOf(3600L, 21_600L, 86_400L, 604_800L)
        val HISTORY_RANGE_LABELS = listOf("1 h", "6 h", "24 h", "7 d")
    }

    @Volatile var snapshot: Snapshot = Snapshot.empty()
        private set
    @Volatile var spec: SystemSpec? = null
    @Volatile var history: HistoryView? = null
    @Volatile var alerts: List<AlertEvent> = emptyList()
        private set
    @Volatile var paused: Boolean = false
    @Volatile var intervalMs: Long = 1000

    val alertEngine = AlertEngine(defaultAlertRules())

    private val ringLock = Any()
    private val rings = HashMap<String, ArrayDeque<Double?>>()

    // --- UI fields: guarded by this ---
    var screen: TuiScreen = TuiScreen.OVERVIEW
        private set
    var dark: Boolean = true
    var procSel: Int = 0
        private set
    var procScroll: Int = 0
        private set
    var procFilter: String = ""
        private set
    var sort: String = "CPU"
        private set
    var sortDesc: Boolean = true
        private set
    var hwScroll: Int = 0
        private set
    var historyTab: Int = 0
        private set
    var historyRangeIdx: Int = 2
        private set
    var prompt: Prompt = Prompt.NONE
        private set
    var promptText: String = ""
        private set
    var confirmTarget: ProcessSample? = null
        private set
    var message: String? = null
        private set
    var messageFg: Fg = Fg.TEXT
        private set
    var messageAtMs: Long = 0
        private set

    // ---------------------------------------------------------------- sampling (sampler thread)

    fun pushSample(snap: Snapshot, events: List<AlertEvent>) {
        synchronized(ringLock) {
            fun push(key: String, value: Double?) {
                val ring = rings.getOrPut(key) { ArrayDeque() }
                ring.addLast(value)
                while (ring.size > RING_CAP) ring.removeFirst()
            }
            push("card.cpu", snap.value("cpu.total.pct"))
            val used = snap.value("mem.used.bytes")
            val total = snap.value("mem.total.bytes")
            push("card.mem", if (used != null && total != null && total > 0) used / total * 100.0 else null)
            val rx = snap.value("net.total.rx.rate")
            val tx = snap.value("net.total.tx.rate")
            push("card.net", if (rx == null && tx == null) null else (rx ?: 0.0) + (tx ?: 0.0))
            push("card.disk", snap.value("vol.root.used.pct"))
            for (meta in METRIC_KEYS) push(meta.key, snap.value(meta.key))
        }
        snapshot = snap
        alerts = events
    }

    fun ringCopy(key: String): List<Double?> = synchronized(ringLock) {
        rings[key]?.toList() ?: emptyList()
    }

    fun ringsSnapshot(): Map<String, List<Double?>> = synchronized(ringLock) {
        rings.mapValues { it.value.toList() }
    }

    // ---------------------------------------------------------------- input (input thread)

    fun handle(p: Press): KeyResult {
        synchronized(this) {
            if (p.key == Key.CTRL_C) return KeyResult.QUIT
            if (prompt != Prompt.NONE) return handlePrompt(p)

            when (p.key) {
                Key.TAB -> { nextScreen(1); return KeyResult.REDRAW }
                Key.SHIFT_TAB -> { nextScreen(-1); return KeyResult.REDRAW }
                Key.PGUP -> { scroll(-5); return KeyResult.REDRAW }
                Key.PGDN -> { scroll(5); return KeyResult.REDRAW }
                else -> {}
            }
            val text = p.text
            if (p.key == Key.OTHER && text.length == 1 && !text[0].isISOControl()) {
                when (text[0]) {
                    'q', 'Q' -> return KeyResult.QUIT
                    '?' -> { screen = if (screen == TuiScreen.HELP) previousScreen() else TuiScreen.HELP; resetScrolls(); return KeyResult.REDRAW }
                    '1', '2', '3', '4', '5', '6' -> { screen = TuiScreen.entries.first { it.digit == text[0] }; resetScrolls(); return KeyResult.REDRAW }
                    'p', 'P' -> { paused = !paused; note(if (paused) "Sampling paused" else "Sampling resumed", Fg.WARN); return KeyResult.REDRAW }
                    't', 'T' -> { dark = !dark; note(if (dark) "Dark theme" else "Light theme", Fg.ACCENT); return KeyResult.REDRAW }
                    'r', 'R' -> {
                        intervalMs = when (intervalMs) { 1000L -> 2000L; 2000L -> 5000L; else -> 1000L }
                        note("Sample rate ${intervalMs / 1000.0} s", Fg.ACCENT); return KeyResult.REDRAW
                    }
                    '/' -> { prompt = Prompt.FILTER; promptText = procFilter; return KeyResult.REDRAW }
                    'k', 'K' -> { return startKill() }
                    'c' -> { toggleSort("CPU", true); return KeyResult.REDRAW }
                    'm' -> { toggleSort("MEMORY", true); return KeyResult.REDRAW }
                    'i' -> { toggleSort("PID", true); return KeyResult.REDRAW } // i = process id
                    'n' -> { toggleSort("NAME", false); return KeyResult.REDRAW }
                    else -> {}
                }
            }
            when (p.key) {
                Key.UP -> moveSel(-1)
                Key.DOWN -> moveSel(1)
                Key.HOME -> if (screen == TuiScreen.HISTORY) historyRangeIdx = 0 else { hwScroll = 0; procSel = 0; procScroll = 0 }
                Key.END -> if (screen == TuiScreen.HISTORY) historyRangeIdx = HISTORY_RANGES.lastIndex
                Key.LEFT -> if (screen == TuiScreen.HISTORY) cycleHistory(-1) else if (screen == TuiScreen.PROCESSES) toggleSort("CPU", true)
                Key.RIGHT -> if (screen == TuiScreen.HISTORY) cycleHistory(1) else if (screen == TuiScreen.PROCESSES) toggleSort("MEMORY", true)
                Key.CTRL_L -> note("redrawn", Fg.FAINT) // changes the frame signature → forced redraw
                else -> {}
            }
            return KeyResult.REDRAW
        }
    }

    private fun handlePrompt(p: Press): KeyResult {
        when (p.key) {
            Key.ESC -> { prompt = Prompt.NONE; promptText = ""; return KeyResult.REDRAW }
            Key.CTRL_C -> return KeyResult.QUIT
            Key.BACKSPACE -> {
                if (promptText.isNotEmpty()) {
                    promptText = if (promptText.last().isSurrogate() && promptText.length >= 2) promptText.dropLast(2)
                    else promptText.dropLast(1)
                }
                return KeyResult.REDRAW
            }
            Key.ENTER -> {
                when (prompt) {
                    Prompt.FILTER -> {
                        procFilter = promptText.trim(); procSel = 0; procScroll = 0
                        note(if (procFilter.isEmpty()) "Filter cleared" else "Filter: $procFilter", Fg.ACCENT)
                    }
                    Prompt.CONFIRM_KILL -> {
                        val target = confirmTarget
                        // y/N: only an explicit "y" ends the process; Enter cancels.
                        if (promptText.trim().equals("y", true)) executeKill(target)
                        else note("Cancelled", Fg.DIM)
                        confirmTarget = null
                    }
                    Prompt.NONE -> {}
                }
                prompt = Prompt.NONE; promptText = ""
                return KeyResult.REDRAW
            }
            Key.OTHER -> {
                val t = p.text
                if (t.isNotEmpty() && t.all { !it.isISOControl() }) promptText += t
                return KeyResult.REDRAW
            }
            else -> {}
        }
        return KeyResult.REDRAW
    }

    private fun startKill(): KeyResult {
        val row = selectedProcess()
        if (row == null) { note("No process selected", Fg.WARN); return KeyResult.REDRAW }
        if (row.pid <= 1L) { note("Refusing to touch pid 1", Fg.BAD); return KeyResult.REDRAW }
        confirmTarget = row
        prompt = Prompt.CONFIRM_KILL
        promptText = ""
        return KeyResult.REDRAW
    }

    private fun executeKill(target: ProcessSample?) {
        if (target == null) return
        val result = processActions.execute(ProcessAction.END, target)
        note(if (result.ok) "Ended ${target.displayName} (pid ${target.pid})" else result.message,
            if (result.ok) Fg.OK else Fg.BAD)
    }

    private fun toggleSort(key: String, descNatural: Boolean) {
        if (sort == key) sortDesc = !sortDesc else { sort = key; sortDesc = descNatural }
        procSel = 0; procScroll = 0
    }

    private fun moveSel(delta: Int) {
        when (screen) {
            TuiScreen.HARDWARE -> hwScroll = (hwScroll + delta).coerceAtLeast(0)
            TuiScreen.HISTORY -> cycleHistory(delta)
            else -> {
                val size = synchronized(this) { filteredLocked().size }
                if (size == 0) { procSel = 0; return }
                procSel = (procSel + delta).coerceIn(0, size - 1)
            }
        }
    }

    private fun scroll(delta: Int) {
        when (screen) {
            TuiScreen.HARDWARE -> hwScroll = (hwScroll + delta).coerceAtLeast(0)
            TuiScreen.PROCESSES -> {
                val size = filteredLocked().size
                procSel = (procSel + delta).coerceIn(0, (size - 1).coerceAtLeast(0))
            }
            else -> {}
        }
    }

    private fun cycleHistory(delta: Int) {
        historyTab = (historyTab + delta + HISTORY_TABS.size) % HISTORY_TABS.size
        history = null // refetch for the new tab
    }

    private fun nextScreen(delta: Int) {
        val idx = TuiScreen.entries.indexOf(screen)
        screen = TuiScreen.entries[(idx + delta + TuiScreen.entries.size) % TuiScreen.entries.size]
        resetScrolls()
    }

    private fun previousScreen(): TuiScreen {
        val idx = TuiScreen.entries.indexOf(screen)
        return TuiScreen.entries[(idx - 1 + TuiScreen.entries.size) % TuiScreen.entries.size]
    }

    private fun resetScrolls() {
        procScroll = 0
        hwScroll = 0
        if (screen == TuiScreen.HISTORY) history = null
    }

    fun note(text: String, fg: Fg) {
        message = text; messageFg = fg; messageAtMs = System.currentTimeMillis()
    }

    /** The row under the selection, or null when the filtered list is empty. */
    private fun selectedProcess(): ProcessSample? = filteredLocked().getOrNull(procSel)

    /** Clamp selection after the process list changed under us. */
    fun clampSelection(visibleRows: Int) {
        synchronized(this) {
            val size = filteredLocked().size
            if (size == 0) { procSel = 0; procScroll = 0; return }
            procSel = procSel.coerceIn(0, size - 1)
            if (procSel < procScroll) procScroll = procSel
            if (procSel >= procScroll + visibleRows) procScroll = procSel - visibleRows + 1
            procScroll = procScroll.coerceIn(0, (size - visibleRows).coerceAtLeast(0))
        }
    }

    /** Sorted + filtered process rows. Call with the state lock held. */
    fun filteredLocked(): List<ProcessSample> {
        val rows = snapshot.processes
        val filter = procFilter
        val base = if (filter.isEmpty()) rows else rows.filter { row ->
            row.displayName.contains(filter, true) ||
                (row.user ?: "").contains(filter, true) ||
                row.pid.toString() == filter
        }
        return when (sort) {
            "CPU" -> if (sortDesc) base.sortedByDescending { it.cpuPct } else base.sortedBy { it.cpuPct }
            "MEMORY" -> if (sortDesc) base.sortedByDescending { it.rssBytes } else base.sortedBy { it.rssBytes }
            "PID" -> if (sortDesc) base.sortedByDescending { it.pid } else base.sortedBy { it.pid }
            else -> if (sortDesc) base.sortedByDescending { it.displayName } else base.sortedBy { it.displayName }
        }
    }

    // ---------------------------------------------------------------- view assembly

    fun buildView(cols: Int, rows: Int, depth: ColorDepth, nowMs: Long): TuiView = synchronized(this) {
        val snap = snapshot
        val visible = (rows - 5 - 2).coerceAtLeast(1)
        clampSelection(visible)
        val filtered = filteredLocked()
        val sel = filtered.getOrNull(procSel)
        TuiView(
            cols = cols,
            rows = rows,
            depth = depth,
            dark = dark,
            screen = screen,
            version = version,
            hostname = snap.hostname.ifBlank { "unknown host" },
            platform = snap.platform.ifBlank { probeNote },
            probeNote = probeNote,
            uptimeLabel = if (snap.uptimeSec > 0) Format.duration(snap.uptimeSec) else "unknown",
            clock = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
            dataDir = dataDir,
            demo = demo,
            paused = paused,
            intervalMs = intervalMs,
            snapshot = snap,
            spec = spec,
            rings = ringsSnapshot(),
            procRows = filtered,
            procSel = if (sel == null) 0 else procSel,
            procScroll = procScroll,
            procFilter = procFilter,
            sortLabel = sort,
            sortDesc = sortDesc,
            hwLines = flattenSpec(spec),
            hwScroll = hwScroll,
            history = history,
            historyTab = historyTab,
            historyRangeIdx = historyRangeIdx,
            prompt = prompt,
            promptText = promptText,
            confirmTarget = confirmTarget,
            message = message?.takeIf { nowMs - messageAtMs < 6_000 }, // transient notices expire
            messageFg = messageFg,
            alerts = alerts,
            terminalTooSmall = cols < 60 || rows < 18
        )
    }

    private fun flattenSpec(spec: SystemSpec?): List<Pair<String, String>> {
        if (spec == null) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (section in spec.sections) {
            out += "##" to section.title
            for (row in section.rows) {
                val value = if (row.sensitive) "•••••• (hidden)" else row.value
                out += row.label to value
            }
        }
        return out
    }
}

/** Formats one metric value for display; never invents a number for a missing value. */
object VFormat {
    fun of(meta: MetricMeta, value: Double?): String = when {
        value == null -> "n/a"
        meta.kind == VKind.PCT -> Format.percent(value, 1)
        meta.kind == VKind.BYTES -> Format.bytes(value)
        meta.kind == VKind.BPS -> Format.bytesPerSecond(value)
        meta.kind == VKind.CELSIUS -> "${Format.number(value, 0)} °C"
        else -> Format.number(value, 0)
    }

    fun ofKind(kind: VKind, value: Double): String = when (kind) {
        VKind.PCT -> Format.percent(value, 1)
        VKind.BYTES -> Format.bytes(value)
        VKind.BPS -> Format.bytesPerSecond(value)
        VKind.CELSIUS -> "${Format.number(value, 0)} °C"
        VKind.COUNT -> Format.number(value, 0)
    }

    /** Scales a ring to a 0..1 normalised value for the bar meters. */
    fun norm(value: Double, scaleMax: Double): Double =
        if (scaleMax > 0) (value / scaleMax).coerceIn(0.0, 1.0) else 0.0

    fun pctRole(pct: Double): Fg = when {
        pct >= 90.0 -> Fg.BAD
        pct >= 70.0 -> Fg.WARN
        else -> Fg.OK
    }

    fun rounded(v: Double): Int = v.roundToInt()
}
