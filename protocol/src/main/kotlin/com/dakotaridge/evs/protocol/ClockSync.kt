package com.dakotaridge.evs.protocol

/**
 * Estimates the offset between a device's clock and the hub's clock, NTP-style.
 *
 * Only the most recent [window] samples count, so the estimate follows crystal drift
 * (cheap boxes drift ~50 ppm, i.e. up to 180 ms an hour) and recovers from clock steps.
 * Within that window, the samples with the shortest round trip are trusted most because
 * they carry the least network jitter.
 *
 * Use a monotonic local clock (Android: SystemClock.elapsedRealtime) so OS time
 * corrections can't jump the estimate.
 */
class ClockSync(private val window: Int = 16) {
    private data class Sample(val offsetMs: Long, val rttMs: Long)

    private val samples = ArrayDeque<Sample>()

    /** Hub time minus local time. Zero until the first sample arrives. */
    @Volatile var offsetMs: Long = 0
        private set

    val sampleCount: Int get() = synchronized(samples) { samples.size }

    /** Enough samples for a trustworthy estimate. */
    val isReady: Boolean get() = sampleCount >= READY_SAMPLES

    /** Record a ping that was sent at [sentMs] and answered at local time [receivedMs]. */
    fun addSample(sentMs: Long, hubMs: Long, receivedMs: Long) {
        val rtt = receivedMs - sentMs
        if (rtt < 0) return
        val offset = hubMs - (sentMs + rtt / 2)
        synchronized(samples) {
            samples.addLast(Sample(offset, rtt))
            while (samples.size > window) samples.removeFirst()
            // Median offset of the lowest-RTT quarter of the window (at least one sample).
            val best = samples.sortedBy { it.rttMs }.take(maxOf(1, samples.size / 4)).map { it.offsetMs }.sorted()
            offsetMs = best[best.size / 2]
        }
    }

    fun hubNow(localNowMs: Long): Long = localNowMs + offsetMs
    fun toLocal(hubMs: Long): Long = hubMs - offsetMs

    companion object {
        const val READY_SAMPLES = 4
        /** Fast pings until the estimate is ready, then one every 2 s (tiny on a LAN). */
        fun pingIntervalMs(samples: Int): Long = if (samples < 8) 250 else 2_000
    }
}
