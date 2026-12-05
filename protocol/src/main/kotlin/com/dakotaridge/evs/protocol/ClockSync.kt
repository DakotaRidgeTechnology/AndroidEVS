package com.dakotaridge.evs.protocol

/**
 * Estimates the offset between a device's clock and the hub's clock, NTP-style.
 * Keeps the samples with the shortest round trip, since those have the least
 * network jitter in them.
 */
class ClockSync(private val keep: Int = 8) {
    private data class Sample(val offsetMs: Long, val rttMs: Long)

    private val samples = ArrayList<Sample>()

    /** Hub time minus local time. Zero until the first sample arrives. */
    @Volatile var offsetMs: Long = 0
        private set

    val sampleCount: Int get() = synchronized(samples) { samples.size }

    /** Record a ping that was sent at [sentMs] and answered at local time [receivedMs]. */
    fun addSample(sentMs: Long, hubMs: Long, receivedMs: Long) {
        val rtt = receivedMs - sentMs
        if (rtt < 0) return
        val offset = hubMs - (sentMs + rtt / 2)
        synchronized(samples) {
            samples += Sample(offset, rtt)
            samples.sortBy { it.rttMs }
            while (samples.size > keep) samples.removeAt(samples.lastIndex)
            // Median of the best (lowest-RTT) half.
            val best = samples.take(maxOf(1, samples.size / 2)).map { it.offsetMs }.sorted()
            offsetMs = best[best.size / 2]
        }
    }

    fun hubNow(localNowMs: Long = System.currentTimeMillis()): Long = localNowMs + offsetMs
    fun toLocal(hubMs: Long): Long = hubMs - offsetMs
}
