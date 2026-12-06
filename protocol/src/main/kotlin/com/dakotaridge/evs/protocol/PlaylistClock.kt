package com.dakotaridge.evs.protocol

/**
 * Where a looping playlist should be at a given hub time, when every item's length is
 * known: the whole list is one timeline that started at [startAtHubMs], round and round.
 * Every screen given the same playlist and start works out the same item and position,
 * so screens stay in step across items, and one that (re)joins late lands in the right
 * place.
 */
class PlaylistClock(private val startAtHubMs: Long, private val durationsMs: List<Long>) {
    /** Item [index], [offsetMs] into it; the item began (this time round) at [itemStartHubMs]. */
    data class Spot(val index: Int, val offsetMs: Long, val itemStartHubMs: Long)

    /** All items have a length: the playlist can be kept in step. */
    val timed: Boolean = durationsMs.isNotEmpty() && durationsMs.all { it > 0 }
    private val total = durationsMs.sum()

    /** Null when not [timed]. */
    fun at(hubMs: Long): Spot? {
        if (!timed) return null
        val elapsed = hubMs - startAtHubMs
        val round = Math.floorDiv(elapsed, total)
        var t = Math.floorMod(elapsed, total)
        var itemStart = startAtHubMs + round * total
        for ((i, d) in durationsMs.withIndex()) {
            if (t < d) return Spot(i, t, itemStart)
            t -= d
            itemStart += d
        }
        return Spot(0, 0, itemStart) // not reached: t < total
    }
}
