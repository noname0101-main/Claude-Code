package net.nover.android.core.tunnel

/** Bits per second through the tunnel: down = received, up = sent. */
data class Throughput(val downBitsPerSecond: Double, val upBitsPerSecond: Double)

/**
 * The live speed of the connection, from the engine's byte counters: the
 * change in received and sent bytes over the last [windowMs] (at least
 * [minSpanMs]) divided by the time. This is the traffic that is flowing, not
 * a speed test. Counters that go back (a new tunnel, or a status that could
 * not be read) start the measurement over.
 */
class ThroughputMeter(private val windowMs: Long = 3_000, private val minSpanMs: Long = 500) {
    private data class Sample(val at: Long, val rx: Long, val tx: Long)

    private val samples = ArrayDeque<Sample>()

    /** Adds a reading taken at [nowMs] (monotonic) and returns the speed, or null when there is not enough data yet. */
    fun sample(nowMs: Long, rxBytes: Long, txBytes: Long): Throughput? {
        val last = samples.lastOrNull()
        if (last != null && (rxBytes < last.rx || txBytes < last.tx || nowMs < last.at)) samples.clear()
        samples.addLast(Sample(nowMs, rxBytes, txBytes))
        // Keep the newest reading that is at least windowMs old as the baseline.
        while (samples.size > 2 && nowMs - samples[1].at >= windowMs) samples.removeFirst()
        val first = samples.first()
        val span = nowMs - first.at
        if (span < minSpanMs) return null
        return Throughput((rxBytes - first.rx) * 8_000.0 / span, (txBytes - first.tx) * 8_000.0 / span)
    }
}
