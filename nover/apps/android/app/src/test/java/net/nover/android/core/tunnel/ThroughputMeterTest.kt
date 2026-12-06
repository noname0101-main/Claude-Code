package net.nover.android.core.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThroughputMeterTest {
    @Test
    fun `speed is the change in the byte counters over the window`() {
        val m = ThroughputMeter(windowMs = 3_000)
        assertNull(m.sample(0, 1_000_000, 100_000)) // one reading is not a speed
        assertNull(m.sample(300, 1_100_000, 100_000)) // too short to divide
        val first = m.sample(1_000, 2_250_000, 225_000)!!
        assertEquals(10_000_000.0, first.downBitsPerSecond, 1.0)
        assertEquals(1_000_000.0, first.upBitsPerSecond, 1.0)
        m.sample(2_000, 3_500_000, 350_000)
        m.sample(3_000, 4_750_000, 475_000)
        // Window: the baseline is the newest reading at least 3 s old (t = 0 → 4 s later t = 1 s).
        val later = m.sample(4_000, 5_000_000, 600_000)!!
        assertEquals((5_000_000 - 2_250_000) * 8.0 / 3.0, later.downBitsPerSecond, 1.0)
    }

    @Test
    fun `an idle tunnel measures zero`() {
        val m = ThroughputMeter()
        m.sample(0, 500, 500)
        assertEquals(0.0, m.sample(1_000, 500, 500)!!.downBitsPerSecond, 0.0)
    }

    @Test
    fun `counters that go back start over`() {
        val m = ThroughputMeter()
        m.sample(0, 5_000_000, 0)
        assertNull(m.sample(1_000, 0, 0)) // status could not be read, or a new tunnel
        assertEquals(8_000.0, m.sample(2_000, 1_000, 0)!!.downBitsPerSecond, 0.1)
    }
}
