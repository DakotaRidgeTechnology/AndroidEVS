package com.dakotaridge.evs.protocol

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Seven perimeter TVs over two simulated hours. "Spread" is the gap between the most-ahead
 * and most-behind screen; at 30 fps one frame is 33 ms.
 */
class SyncSimulationTest {
    private val twoHours = 2 * 60 * 60 * 1000L
    private fun sim(seed: Int = 1, ppm: Double = 50.0, jumps: List<Triple<Long, Int, Long>> = emptyList(),
                    spikes: Double = 0.01, net: Double = 1.0) =
        SyncSimulator(seed = seed, ppmRange = ppm, clockJumps = jumps, spikeChance = spikes, networkScale = net,
            pingIntervalMs = ClockSync::pingIntervalMs, minClockSamples = ClockSync.READY_SAMPLES)

    private fun check(name: String, r: SyncSimulator.Result, p95: Double = 40.0, max: Double = 120.0) {
        println("$name: $r")
        assertNotNull(r.convergedAfterMs, "$name never converged")
        assertTrue(r.p95 <= p95, "$name p95 spread ${r.p95} ms > $p95")
        assertTrue(r.max <= max, "$name max spread ${r.max} ms > $max")
    }

    @Test fun typicalWiredNetwork() = (1..3).forEach { check("seed $it", sim(seed = it).run(twoHours)) }

    @Test fun cheapCrystals() = check("100 ppm crystals", sim(ppm = 100.0).run(twoHours))

    @Test fun clockStepOnOneBox() =
        check("300 ms clock step on box 3", sim(jumps = listOf(Triple(30 * 60_000L, 3, 300L))).run(twoHours), max = 400.0)

    @Test fun busyNetwork() = check("5% latency spikes, 3x jitter", sim(spikes = 0.05, net = 3.0).run(twoHours))

    @Test fun nonLoopingVideo() = check("non-looping 10 min video", sim().run(10 * 60_000L, mediaDurationMs = 3_600_000, loop = false))

    /**
     * One box re-buffers for ~2 s after every seek and starts 4 s late (heavy file, busy
     * network). It must still converge, without a storm of seeks.
     */
    @Test fun slowSeekingBox() {
        val slow = { c: () -> DriftCorrector -> SyncSimulator(
            newCorrector = c,
            pingIntervalMs = ClockSync::pingIntervalMs, minClockSamples = ClockSync.READY_SAMPLES,
            seekLatencyMs = { if (it == 2) 1_500.0..2_500.0 else 100.0..400.0 },
            bufferMs = { if (it == 2) 6_000.0..6_500.0 else 300.0..1_500.0 },
        ).run(30 * 60_000L) }
        // For the record: the first version (no cooldown, no aim-ahead) on the same box.
        println("slow-seeking box, original corrector: " + slow { DriftCorrector(seekCooldownMs = 0, maxSeekLeadMs = 0) })
        val r = SyncSimulator(
            pingIntervalMs = ClockSync::pingIntervalMs, minClockSamples = ClockSync.READY_SAMPLES,
            seekLatencyMs = { if (it == 2) 1_500.0..2_500.0 else 100.0..400.0 },
            bufferMs = { if (it == 2) 6_000.0..6_500.0 else 300.0..1_500.0 },
        ).run(30 * 60_000L)
        println("slow-seeking box: $r")
        assertTrue(r.seeks <= 3, "seek storm: ${r.seeks} seeks")
        assertTrue(r.p95 <= 40.0, "p95 ${r.p95}")
    }
}
