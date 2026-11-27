package dev.pulse.core.model

/** Dimension of a unit. Used for axis scaling and for validating derived formulas. */
enum class Dimension {
    RATIO, BYTES, BYTES_PER_SECOND, BITS_PER_SECOND, FREQUENCY, TEMPERATURE,
    POWER, VOLTAGE, ROTATION, COUNT, RATE, TIME, TEXT
}

/**
 * Every unit Pulse can display. The symbol is what the UI prints; the dimension drives
 * scaling and conversion. Never format a bare number: a value without a unit is a bug.
 */
enum class Unit(val symbol: String, val dimension: Dimension) {
    PERCENT("%", Dimension.RATIO),
    RATIO("", Dimension.RATIO),
    BYTES("B", Dimension.BYTES),
    BYTES_PER_SECOND("B/s", Dimension.BYTES_PER_SECOND),
    BITS_PER_SECOND("bit/s", Dimension.BITS_PER_SECOND),
    MEGAHERTZ("MHz", Dimension.FREQUENCY),
    GIGAHERTZ("GHz", Dimension.FREQUENCY),
    MEGATRANSFERS_PER_SECOND("MT/s", Dimension.FREQUENCY),
    CELSIUS("°C", Dimension.TEMPERATURE),
    WATTS("W", Dimension.POWER),
    VOLTS("V", Dimension.VOLTAGE),
    RPM("rpm", Dimension.ROTATION),
    COUNT("", Dimension.COUNT),
    RATE_PER_SECOND("/s", Dimension.RATE),
    IOPS("IOPS", Dimension.RATE),
    MILLISECONDS("ms", Dimension.TIME),
    SECONDS("s", Dimension.TIME),
    HOURS("h", Dimension.TIME),
    EPOCH_MS("", Dimension.TIME),
    TEXT("", Dimension.TEXT),
    ENUM("", Dimension.TEXT),
    BOOLEAN("", Dimension.TEXT)
}

/** How a value was obtained. Shown as a chip in the spec sheet and on hover. */
enum class Provenance(val label: String, val short: String) {
    MEASURED("Measured", "M"),
    DERIVED("Derived", "D"),
    ESTIMATED("Estimated", "E"),
    REPORTED("Reported by OS", "R");

    companion object {
        fun parse(s: String): Provenance = entries.firstOrNull { it.name.equals(s, true) } ?: MEASURED
    }
}

/** The state of a series at a point in time. UNAVAILABLE is a first-class, explainable value. */
sealed class MetricState {
    data object Ok : MetricState()
    data object Stale : MetricState()
    data class Unavailable(val reason: String) : MetricState()
    data class Error(val message: String) : MetricState()

    val isOk: Boolean get() = this is Ok
    val reasonOrNull: String?
        get() = when (this) {
            is Unavailable -> reason
            is Error -> message
            else -> null
        }
}

enum class SeriesKind {
    /** Instantaneous value. */
    GAUGE,

    /** Monotonic counter; the pipeline converts it to a rate. */
    COUNTER,

    /** Computed from other series. */
    DERIVED,

    /** Text value (spec sheet, adapter names). */
    TEXT,

    /** Enumerated value rendered through a mapping. */
    ENUM,

    /** Boolean rendered as yes/no or an on/off dot. */
    BOOLEAN
}

enum class MetricGroup(val title: String) {
    SYSTEM("System"),
    CPU("CPU"),
    MEMORY("Memory"),
    GPU("GPU"),
    STORAGE("Storage"),
    NETWORK("Network"),
    POWER("Power"),
    THERMAL("Thermal"),
    PROCESS("Processes"),
    SPEC("Specification")
}

/**
 * Definition of one series. This is the single source of truth: probes may not emit an id
 * that is not resolvable here, and the UI reads label/unit/precision from this object rather
 * than hard-coding them.
 */
data class MetricDef(
    val id: String,
    val label: String,
    val unit: Unit,
    val kind: SeriesKind,
    val group: MetricGroup,
    val min: Double = 0.0,
    val max: Double = Double.POSITIVE_INFINITY,
    val precision: Int = 0,
    val tier: Int = 0,
    val provenance: Provenance = Provenance.MEASURED,
    val cadenceMs: Long = 1_000,
    val retention: Retention = Retention.TEN_SECONDS,
    val unavailableReason: String? = null
) {
    fun accepts(value: Double): Boolean =
        value.isFinite() && value >= min && value <= max

    /** Clamp a measured value into the declared domain, or null if it is not plausible. */
    fun sanitize(value: Double?): Double? {
        if (value == null || !value.isFinite()) return null
        if (value < min || value > max) return null
        return value
    }
}

enum class Retention { RING, TEN_SECONDS, ONE_MINUTE, FIFTEEN_MINUTES, NONE }
