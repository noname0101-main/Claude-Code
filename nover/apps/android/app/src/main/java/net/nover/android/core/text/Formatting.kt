package net.nover.android.core.text

import java.text.NumberFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale

object Formatting {
    private val units = arrayOf("B", "kB", "MB", "GB", "TB", "PB")

    /** Byte counts with SI units, one decimal from kB up: "980 B", "1.2 MB". */
    fun bytes(value: Long, locale: Locale = Locale.getDefault()): String {
        if (value < 1000) return "${value.coerceAtLeast(0)} B"
        var v = value.toDouble()
        var unit = 0
        while (v >= 999.95 && unit < units.lastIndex) {
            v /= 1000.0
            unit++
        }
        val nf = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }
        return "${nf.format(v)} ${units[unit]}"
    }

    /** A bit rate in decimal units: "512 kbit/s", "24.1 Mbit/s", "312 Mbit/s", "1.25 Gbit/s"; "—" when unknown. */
    fun bitRate(bitsPerSecond: Double?, locale: Locale = Locale.getDefault()): String {
        if (bitsPerSecond == null || !bitsPerSecond.isFinite() || bitsPerSecond < 0) return "—"
        val nf = NumberFormat.getNumberInstance(locale)
        fun fmt(v: Double, digits: Int) = nf.apply {
            minimumFractionDigits = digits
            maximumFractionDigits = digits
        }.format(v)
        return when {
            bitsPerSecond < 1e6 -> "${fmt(bitsPerSecond / 1e3, 0)} kbit/s"
            bitsPerSecond < 1e8 -> "${fmt(bitsPerSecond / 1e6, 1)} Mbit/s"
            bitsPerSecond < 1e9 -> "${fmt(bitsPerSecond / 1e6, 0)} Mbit/s"
            else -> "${fmt(bitsPerSecond / 1e9, 2)} Gbit/s"
        }
    }

    /** Elapsed time as "HH:MM:SS" (hours keep growing past 99). */
    fun duration(millis: Long): String {
        val total = (millis.coerceAtLeast(0)) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return "%02d:%02d:%02d".format(Locale.ROOT, h, m, s)
    }

    /** Parses an RFC 3339 timestamp from the API, or null. */
    fun parseInstant(text: String?): Instant? {
        if (text.isNullOrBlank()) return null
        return try {
            Instant.parse(text)
        } catch (_: DateTimeParseException) {
            try {
                OffsetDateTime.parse(text).toInstant()
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}
