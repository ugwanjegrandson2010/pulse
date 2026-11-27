package dev.pulse.core.model

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Presentation-layer formatting. Nothing here is stored: the database keeps raw doubles and
 * rounding happens exactly once, at the edge, so charts and tables can never disagree.
 */
object Format {

    private const val NBSP = "\u00A0"

    fun number(value: Double, precision: Int = 0, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!value.isFinite()) return "—"
        val p = precision.coerceIn(0, 3)
        val factor = when (p) { 0 -> 1.0; 1 -> 10.0; 2 -> 100.0; else -> 1000.0 }
        val rounded = (value * factor).roundToLong() / factor
        val pattern = if (p == 0) "#,##0" else "#,##0." + "0".repeat(p)
        return java.text.DecimalFormat(pattern, java.text.DecimalFormatSymbols.getInstance(locale))
            .format(rounded)
    }

    /** SI byte scaling: 1.4 GB. */
    fun bytes(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!value.isFinite()) return "—"
        val units = arrayOf("B", "kB", "MB", "GB", "TB", "PB")
        var v = abs(value)
        var i = 0
        while (v >= 1000.0 && i < units.lastIndex) { v /= 1000.0; i++ }
        val sign = if (value < 0) "-" else ""
        return sign + number(v, if (i == 0) 0 else precision, locale) + NBSP + units[i]
    }

    /** IEC byte scaling: 1.3 GiB. */
    fun bytesIec(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!value.isFinite()) return "—"
        val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB", "PiB")
        var v = abs(value)
        var i = 0
        while (v >= 1024.0 && i < units.lastIndex) { v /= 1024.0; i++ }
        val sign = if (value < 0) "-" else ""
        return sign + number(v, if (i == 0) 0 else precision, locale) + NBSP + units[i]
    }

    fun bytesPerSecond(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String =
        bytes(value, precision, locale) + "/s"

    fun bitsPerSecond(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!value.isFinite()) return "—"
        val units = arrayOf("bit/s", "kbit/s", "Mbit/s", "Gbit/s", "Tbit/s")
        var v = abs(value)
        var i = 0
        while (v >= 1000.0 && i < units.lastIndex) { v /= 1000.0; i++ }
        val sign = if (value < 0) "-" else ""
        return sign + number(v, if (i == 0) 0 else precision, locale) + NBSP + units[i]
    }

    fun percent(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String =
        number(value, precision, locale) + NBSP + "%"

    fun temperature(value: Double, precision: Int = 0, locale: java.util.Locale = java.util.Locale.ROOT): String =
        number(value, precision, locale) + NBSP + "°C"

    fun celsiusToFahrenheit(c: Double): Double = c * 9.0 / 5.0 + 32.0

    fun frequencyMhz(value: Double, locale: java.util.Locale = java.util.Locale.ROOT): String =
        if (value >= 1000.0) number(value / 1000.0, 2, locale) + NBSP + "GHz"
        else number(value, 0, locale) + NBSP + "MHz"

    fun watts(value: Double, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String =
        number(value, precision, locale) + NBSP + "W"

    fun count(value: Double, locale: java.util.Locale = java.util.Locale.ROOT): String = number(value, 0, locale)

    fun ratePerSecond(value: Double, precision: Int = 0, locale: java.util.Locale = java.util.Locale.ROOT): String =
        number(value, precision, locale) + NBSP + "/s"

    /** Human duration: 3 d 4 h, 2 h 11 min, 42 s. */
    fun duration(seconds: Double, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!seconds.isFinite() || seconds < 0) return "—"
        val total = seconds.roundToLong()
        val d = total / 86_400
        val h = (total % 86_400) / 3_600
        val m = (total % 3_600) / 60
        val s = total % 60
        return when {
            d > 0 -> "$d${NBSP}d ${h}${NBSP}h"
            h > 0 -> "$h${NBSP}h ${m}${NBSP}min"
            m > 0 -> "$m${NBSP}min ${s}${NBSP}s"
            else -> "$s${NBSP}s"
        }
    }

    /** Compact axis label: 1.2k, 3.4M. */
    fun compact(value: Double, locale: java.util.Locale = java.util.Locale.ROOT): String {
        if (!value.isFinite()) return "—"
        val a = abs(value)
        return when {
            a >= 1_000_000_000 -> number(value / 1_000_000_000, 1, locale) + "G"
            a >= 1_000_000 -> number(value / 1_000_000, 1, locale) + "M"
            a >= 1_000 -> number(value / 1_000, 1, locale) + "k"
            else -> number(value, if (a < 10 && a != 0.0) 1 else 0, locale)
        }
    }

    fun unitSymbol(unit: Unit): String = unit.symbol

    /** Format a raw value according to its unit, used by cards, tables and the spec sheet. */
    fun auto(value: Double, unit: Unit, precision: Int = 1, locale: java.util.Locale = java.util.Locale.ROOT): String =
        when (unit) {
            Unit.PERCENT -> percent(value, precision, locale)
            Unit.BYTES -> bytes(value, precision, locale)
            Unit.BYTES_PER_SECOND -> bytesPerSecond(value, precision, locale)
            Unit.BITS_PER_SECOND -> bitsPerSecond(value, precision, locale)
            Unit.MEGAHERTZ -> frequencyMhz(value, locale)
            Unit.GIGAHERTZ -> number(value, 2, locale) + NBSP + "GHz"
            Unit.MEGATRANSFERS_PER_SECOND -> number(value, 0, locale) + NBSP + "MT/s"
            Unit.CELSIUS -> temperature(value, precision, locale)
            Unit.WATTS -> watts(value, precision, locale)
            Unit.VOLTS -> number(value, 3, locale) + NBSP + "V"
            Unit.RPM -> number(value, 0, locale) + NBSP + "rpm"
            Unit.RATE_PER_SECOND -> ratePerSecond(value, precision, locale)
            Unit.IOPS -> number(value, 0, locale) + NBSP + "IOPS"
            Unit.MILLISECONDS -> number(value, precision, locale) + NBSP + "ms"
            Unit.SECONDS -> duration(value, locale)
            Unit.HOURS -> number(value, 0, locale) + NBSP + "h"
            Unit.COUNT, Unit.RATIO, Unit.EPOCH_MS, Unit.TEXT, Unit.ENUM, Unit.BOOLEAN ->
                if (unit == Unit.RATIO) number(value, 2, locale) else number(value, precision, locale)
        }

    /** Mask a serial or identifier, keeping the last four characters. */
    fun maskIdentifier(value: String?, keepLast: Int = 4): String {
        if (value.isNullOrBlank()) return "—"
        val trimmed = value.trim()
        if (trimmed.length <= keepLast) return "•".repeat(trimmed.length)
        return "•".repeat((trimmed.length - keepLast).coerceAtMost(12)) + trimmed.takeLast(keepLast)
    }

    fun maskMac(mac: String?): String {
        if (mac.isNullOrBlank()) return "—"
        val parts = mac.split(":", "-")
        if (parts.size != 6) return maskIdentifier(mac)
        return parts.take(3).joinToString(":") { "••" } + ":••:••:••"
    }
}
