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
 * simulated and tested off-device. One instance per player per schedule.
 *
 * Seeking is self-tuning: a seek takes time to re-buffer, so the player would land
 * behind and seek again forever (a "seek storm" seen on the emulator). Each seek aims
 * ahead by the delay the last one actually had, and seeks are rate-limited.
 */
class DriftCorrector(
    val seekThresholdMs: Long = 750,
    val deadBandMs: Long = 25,
    val maxSpeedAdjust: Float = 0.05f,
    /** Speed change per ms of error: 1/2000 means 100 ms off -> 5% faster or slower. */
    val gainPerMs: Float = 1f / 2000f,
    val seekCooldownMs: Long = 5_000,
    val maxSeekLeadMs: Long = 5_000,
) {
    private var lastSeekAtLocal: Long? = null
    private var awaitingSeekResult = false
    /** How far ahead of schedule to aim a seek, learned from the previous seek. */
    var seekLeadMs: Long = 0
        private set

    fun expectedPosition(s: SyncSchedule, hubNowMs: Long, durationMs: Long?): Long {
        val p = s.startPositionMs + (hubNowMs - s.startAtHubMs)
        return if (s.loop && durationMs != null && durationMs > 0) Math.floorMod(p, durationMs) else p
    }

    /** Signed error: positive means this player is ahead of schedule. */
    fun error(s: SyncSchedule, hubNowMs: Long, actualMs: Long, durationMs: Long?): Long {
        val e = actualMs - expectedPosition(s, hubNowMs, durationMs)
        return if (s.loop && durationMs != null && durationMs > 0) Math.floorMod(e + durationMs / 2, durationMs) - durationMs / 2 else e
    }

    /** Call about once a second while the player is actually playing (not buffering). */
    fun correct(s: SyncSchedule, hubNowMs: Long, actualMs: Long, durationMs: Long?, localNowMs: Long): Correction {
        val e = error(s, hubNowMs, actualMs, durationMs)
        if (awaitingSeekResult) {
            // First reading after a seek: landed e ms off. Adjust the lead for next time.
            seekLeadMs = (seekLeadMs - e).coerceIn(0, maxSeekLeadMs)
            awaitingSeekResult = false
        }
        val canSeek = lastSeekAtLocal.let { it == null || localNowMs - it >= seekCooldownMs }
        return when {
            abs(e) > seekThresholdMs && canSeek -> {
                lastSeekAtLocal = localNowMs
                awaitingSeekResult = true
                Correction.Seek(expectedPosition(s, hubNowMs + seekLeadMs, durationMs))
            }
            abs(e) > deadBandMs -> Correction.Speed(1f - (e * gainPerMs).coerceIn(-maxSpeedAdjust, maxSpeedAdjust))
            else -> Correction.Speed(1f)
        }
    }
}
