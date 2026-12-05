package com.dakotaridge.evs.protocol

import kotlin.math.abs

/** When and where a synced video should be: [startPositionMs] at hub time [startAtHubMs]. */
data class SyncSchedule(val startAtHubMs: Long, val startPositionMs: Long, val loop: Boolean)

sealed interface Correction {
    data object None : Correction
    data class Speed(val speed: Float) : Correction
    data class Seek(val positionMs: Long) : Correction
}

/**
 * Keeps one player on a shared schedule. Small errors are fixed by nudging playback
 * speed (invisible to viewers), large ones by seeking. Pure logic so it can be
 * simulated and tested off-device.
 */
class DriftCorrector(
    val seekThresholdMs: Long = 750,
    val deadBandMs: Long = 25,
    val maxSpeedAdjust: Float = 0.05f,
    /** Speed change per ms of error: 1/2000 means 100 ms off -> 5% faster or slower. */
    val gainPerMs: Float = 1f / 2000f,
) {
    fun expectedPosition(s: SyncSchedule, hubNowMs: Long, durationMs: Long?): Long {
        val p = s.startPositionMs + (hubNowMs - s.startAtHubMs)
        return if (s.loop && durationMs != null && durationMs > 0) Math.floorMod(p, durationMs) else p
    }

    /** Signed error: positive means this player is ahead of schedule. */
    fun error(s: SyncSchedule, hubNowMs: Long, actualMs: Long, durationMs: Long?): Long {
        val e = actualMs - expectedPosition(s, hubNowMs, durationMs)
        return if (s.loop && durationMs != null && durationMs > 0) Math.floorMod(e + durationMs / 2, durationMs) - durationMs / 2 else e
    }

    fun correct(s: SyncSchedule, hubNowMs: Long, actualMs: Long, durationMs: Long?): Correction {
        val e = error(s, hubNowMs, actualMs, durationMs)
        return when {
            abs(e) > seekThresholdMs -> Correction.Seek(expectedPosition(s, hubNowMs, durationMs))
            abs(e) > deadBandMs -> Correction.Speed(1f - (e * gainPerMs).coerceIn(-maxSpeedAdjust, maxSpeedAdjust))
            else -> Correction.Speed(1f)
        }
    }
}
