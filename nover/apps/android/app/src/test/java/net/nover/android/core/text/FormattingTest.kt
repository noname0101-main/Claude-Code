package net.nover.android.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.Locale

class FormattingTest {
    @Test
    fun `bytes use SI units with one decimal`() {
        assertEquals("0 B", Formatting.bytes(0, Locale.US))
        assertEquals("999 B", Formatting.bytes(999, Locale.US))
        assertEquals("1.0 kB", Formatting.bytes(1000, Locale.US))
        assertEquals("1.5 MB", Formatting.bytes(1_500_000, Locale.US))
        assertEquals("2.3 GB", Formatting.bytes(2_345_678_901, Locale.US))
        // Rounds up to the next unit instead of showing "1000.0 kB".
        assertEquals("1.0 MB", Formatting.bytes(999_990, Locale.US))
    }

    @Test
    fun `bytes follow the locale's decimal separator`() {
        assertEquals("1,5 MB", Formatting.bytes(1_500_000, Locale.forLanguageTag("da-DK")))
    }

    @Test
    fun `duration is HH MM SS`() {
        assertEquals("00:00:00", Formatting.duration(0))
        assertEquals("00:00:00", Formatting.duration(-5_000))
        assertEquals("00:01:05", Formatting.duration(65_999))
        assertEquals("01:00:00", Formatting.duration(3_600_000))
        assertEquals("100:00:01", Formatting.duration(360_001_000))
    }

    @Test
    fun `timestamps from the API are parsed`() {
        assertEquals(Instant.parse("2026-01-02T03:04:05Z"), Formatting.parseInstant("2026-01-02T03:04:05Z"))
        assertEquals(Instant.parse("2026-01-02T02:04:05Z"), Formatting.parseInstant("2026-01-02T03:04:05+01:00"))
        assertNull(Formatting.parseInstant(""))
        assertNull(Formatting.parseInstant(null))
        assertNull(Formatting.parseInstant("yesterday"))
    }

    @Test
    fun `bit rates use decimal units and the locale's separator`() {
        val en = java.util.Locale.ENGLISH
        assertEquals("—", Formatting.bitRate(null, en))
        assertEquals("—", Formatting.bitRate(-1.0, en))
        assertEquals("0 kbit/s", Formatting.bitRate(0.0, en))
        assertEquals("512 kbit/s", Formatting.bitRate(512_000.0, en))
        assertEquals("24.1 Mbit/s", Formatting.bitRate(24_123_456.0, en))
        assertEquals("24,1 Mbit/s", Formatting.bitRate(24_123_456.0, java.util.Locale.forLanguageTag("da")))
        assertEquals("312 Mbit/s", Formatting.bitRate(312_000_000.0, en))
        assertEquals("1.25 Gbit/s", Formatting.bitRate(1_250_000_000.0, en))
    }
}
