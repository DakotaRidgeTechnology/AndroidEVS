package com.dakotaridge.evs.protocol

import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

/**
 * Discrete-time simulation of one hub and N players running the real [ClockSync] and
 * [DriftCorrector]. Each simulated box has its own clock offset and crystal drift, network
 * jitter with occasional spikes, buffering time, start latency, seek latency and a small
 * gap at every loop. The hub's clock is the reference ("true") time.
 */
class SyncSimulator(
    private val players: Int = 7,
    private val seed: Int = 1,
    private val stepMs: Double = 5.0,
    private val pingIntervalMs: (samples: Int) -> Long,
    /** One corrector per box, as on the real TVs. */
    private val newCorrector: () -> DriftCorrector = { DriftCorrector() },
    private val correctionPeriodMs: Long = 1_000,
    /** Wait for this many clock samples before honouring a start time. */
    private val minClockSamples: Int = 0,
    /** Box clocks: 'wall' ~ NTP-synced (±offsetMs), 'monotonic' = since boot (huge offsets). */
    private val clockOffsetRangeMs: Long = 3_000,
    private val ppmRange: Double = 50.0,
    private val spikeChance: Double = 0.01,
    private val networkScale: Double = 1.0,
    /** Clock steps mid-run (like an NTP correction): (true time, player index, jump ms). */
    private val clockJumps: List<Triple<Long, Int, Long>> = emptyList(),
    /** Re-buffer time after a seek, per box (a struggling box takes seconds). */
    private val seekLatencyMs: (box: Int) -> ClosedFloatingPointRange<Double> = { 100.0..400.0 },
    /** Buffering before first start, per box. */
    private val bufferMs: (box: Int) -> ClosedFloatingPointRange<Double> = { 300.0..1_500.0 },
) {
    data class Result(
        val p50: Double, val p95: Double, val p99: Double, val max: Double,
        val seeks: Int, val convergedAfterMs: Long?, val maxAbsErrorVsHub: Double,
    ) {
        override fun toString() =
            "spread p50=%.1f p95=%.1f p99=%.1f max=%.1f ms | seeks=%d | within 40ms after %s | worst vs hub %.1f ms"
                .format(p50, p95, p99, max, seeks, convergedAfterMs?.let { "${it}ms" } ?: "never", maxAbsErrorVsHub)
    }

    private val rnd = Random(seed)

    private inner class Box(val index: Int) {
        var offset = rnd.nextLong(-clockOffsetRangeMs, clockOffsetRangeMs + 1).toDouble()
        val ppm = rnd.nextDouble(-ppmRange, ppmRange) * 1e-6
        val clock = ClockSync()
        val bufferMs = bufferMs(index).let { rnd.nextDouble(it.start, it.endInclusive) }
        val corrector = newCorrector()
        val startLatencyMs = rnd.nextDouble(40.0, 250.0)
        fun local(t: Double) = offset + t * (1 + ppm)

        var nextPingLocal = local(0.0)
        val inFlight = ArrayList<DoubleArray>() // [sentLocal, hubMs, arriveBackTrue]

        var schedule: SyncSchedule? = null
        var playCmdAt = Double.NaN      // true time Play arrives
        var readyAt = Double.NaN        // true time buffering completes
        var localStart = Double.NaN
        var movingFrom = Double.NaN     // true time frames start moving
        var pos = 0.0
        var speed = 1.0
        var nextCorrectionLocal = Double.NaN
        var seeks = 0
        var started = false
        fun moving(t: Double) = started && t >= movingFrom
    }

    private fun oneWay(): Double {
        val base = (0.3 + -ln(1 - rnd.nextDouble()) * 0.5) * networkScale
        return if (rnd.nextDouble() < spikeChance) base + rnd.nextDouble(20.0, 150.0) else base
    }

    fun run(durationMs: Long, startAtHubMs: Long = 5_000, mediaDurationMs: Long = 60_000, loop: Boolean = true): Result {
        val boxes = List(players) { Box(it) }
        // The hub sends Play at startAt - 2 s (its sync lead); each box gets it after network delay.
        val schedule = SyncSchedule(startAtHubMs, 0, loop)
        boxes.forEach { it.playCmdAt = startAtHubMs - 2_000 + oneWay() }

        val spreads = ArrayList<Double>()
        var worstVsHub = 0.0
        var convergedAt: Long? = null
        var t = 0.0
        val warmupUntil = startAtHubMs + 10_000
        var nextSample = warmupUntil.toDouble()
        val jumps = clockJumps.toMutableList()

        while (t < durationMs) {
            jumps.removeAll { (at, i, jump) -> if (t >= at) { boxes[i].offset += jump; true } else false }
            for (b in boxes) {
                val now = b.local(t)
                // --- clock sync pings ---
                if (now >= b.nextPingLocal) {
                    val up = oneWay(); val down = oneWay()
                    b.inFlight += doubleArrayOf(now, t + up, t + up + down)
                    b.nextPingLocal = now + pingIntervalMs(b.clock.sampleCount)
                }
                val it = b.inFlight.iterator()
                while (it.hasNext()) {
                    val p = it.next()
                    if (t >= p[2]) { b.clock.addSample(p[0].toLong(), p[1].toLong(), now.toLong()); it.remove() }
                }
                // --- receive Play, buffer, start on schedule ---
                if (b.schedule == null && t >= b.playCmdAt && b.clock.sampleCount >= minClockSamples) {
                    b.schedule = schedule
                    b.localStart = b.clock.toLocal(schedule.startAtHubMs).toDouble()
                    val late = (now - b.localStart).coerceAtLeast(0.0)
                    b.pos = schedule.startPositionMs + late
                    b.readyAt = t + b.bufferMs
                }
                if (b.schedule != null && !b.started && t >= b.readyAt && now >= b.localStart) {
                    b.started = true
                    b.movingFrom = t + b.startLatencyMs
                    b.nextCorrectionLocal = now + correctionPeriodMs
                }
                // --- media clock runs on the box's own crystal ---
                if (b.moving(t)) {
                    b.pos += stepMs * b.speed * (1 + b.ppm)
                    if (loop && b.pos >= mediaDurationMs) {
                        b.pos -= mediaDurationMs
                        b.movingFrom = t + rnd.nextDouble(0.0, 30.0) // small gap at each loop
                    }
                }
                // --- once a second: drift correction ---
                if (b.started && now >= b.nextCorrectionLocal) {
                    b.nextCorrectionLocal += correctionPeriodMs
                    if (b.moving(t)) {
                        when (val c = b.corrector.correct(schedule, b.clock.hubNow(now.toLong()), b.pos.toLong(), mediaDurationMs, now.toLong())) {
                            is Correction.Seek -> {
                                b.seeks++; b.pos = c.positionMs.toDouble(); b.speed = 1.0
                                val lat = seekLatencyMs(b.index)
                                b.movingFrom = t + rnd.nextDouble(lat.start, lat.endInclusive) // re-buffer after seek
                            }
                            is Correction.Speed -> b.speed = c.speed.toDouble()
                            Correction.None -> Unit
                        }
                    }
                }
            }
            // --- measure ---
            if (t >= nextSample) {
                nextSample += 100
                val expected = boxes[0].corrector.expectedPosition(schedule, t.toLong(), mediaDurationMs)
                val errs = boxes.map { b ->
                    var e = b.pos - expected
                    if (loop) e = Math.floorMod(e.toLong() + mediaDurationMs / 2, mediaDurationMs) - mediaDurationMs / 2.0
                    e
                }
                val spread = errs.max() - errs.min()
                spreads += spread
                worstVsHub = maxOf(worstVsHub, errs.maxOf { abs(it) })
                if (convergedAt == null && spread <= 40) convergedAt = t.toLong() - startAtHubMs
                if (spread > 40 && t < warmupUntil + 60_000) convergedAt = null
            }
            t += stepMs
        }
        spreads.sort()
        fun pct(p: Double) = spreads[((spreads.size - 1) * p).toInt()]
        return Result(pct(0.5), pct(0.95), pct(0.99), spreads.last(), boxes.sumOf { it.seeks }, convergedAt, worstVsHub)
    }
}
