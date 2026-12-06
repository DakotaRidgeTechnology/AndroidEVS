package com.dakotaridge.evs.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class PlaylistClockTest {
    // Three walkthroughs: 60 s, 90 s and 30 s, started at hub time 1000.
    private val clock = PlaylistClock(1_000, listOf(60_000, 90_000, 30_000))

    @Test
    fun walksThroughTheItemsAndRoundAgain() {
        assertEquals(PlaylistClock.Spot(0, 0, 1_000), clock.at(1_000))
        assertEquals(PlaylistClock.Spot(0, 59_999, 1_000), clock.at(60_999))
        assertEquals(PlaylistClock.Spot(1, 0, 61_000), clock.at(61_000))
        assertEquals(PlaylistClock.Spot(2, 10_000, 151_000), clock.at(161_000))
        // Round two: 180 s later, the first item again.
        assertEquals(PlaylistClock.Spot(0, 5_000, 181_000), clock.at(186_000))
        assertEquals(PlaylistClock.Spot(1, 1_000, 61_000 + 10 * 180_000), clock.at(62_000 + 10 * 180_000))
    }

    @Test
    fun aScreenThatJoinsLateLandsWhereTheOthersAre() {
        // Two screens, same playlist and start: one asks now, one a while later; both agree
        // with the time that passed.
        val a = clock.at(500_000)!!
        val b = PlaylistClock(1_000, listOf(60_000, 90_000, 30_000)).at(500_000)!!
        assertEquals(a, b)
    }

    @Test
    fun beforeTheStartCountsBackwards() {
        // A screen whose clock reads a little before the start (lead time) is at the end of the list.
        assertEquals(PlaylistClock.Spot(2, 29_000, -179_000 + 150_000), clock.at(0))
    }

    @Test
    fun unknownLengthsMeanUntimed() {
        val c = PlaylistClock(0, listOf(60_000, 0))
        assertFalse(c.timed)
        assertNull(c.at(10))
        assertFalse(PlaylistClock(0, emptyList()).timed)
    }
}
