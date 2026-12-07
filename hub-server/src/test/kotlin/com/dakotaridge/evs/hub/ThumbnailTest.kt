package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvHello
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThumbnailTest {
    private class Quiet : Peer { val got = mutableListOf<Message>(); override fun send(message: Message) { got += message } }

    @Test
    fun aScreensPictureIsKeptAndTabletsHearOnlyWhenItChanges() {
        val fleet = Fleet()
        fleet.tvConnected(TvHello("p1", "onn", "1"), Quiet())
        val tablet = Quiet().also { fleet.controllerConnected(it) }
        fun version() = fleet.snapshot().single().thumbVersion
        assertEquals(0, version(), "none yet")

        val logo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        fleet.thumbnail("p1", logo)
        val v1 = version()
        assertTrue(v1 > 0)
        assertContentEquals(logo, fleet.thumbnail("p1"))

        // The same picture again (a still standby screen): nobody is told.
        val before = tablet.got.size
        fleet.thumbnail("p1", logo.copyOf())
        assertEquals(before, tablet.got.size)
        assertEquals(v1, version())

        // A new one (a video playing): a new version, and the tablets hear of it.
        fleet.thumbnail("p1", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9))
        assertTrue(version() > v1)
        assertTrue(tablet.got.size > before)

        // Unknown screens and oversized pictures are ignored.
        fleet.thumbnail("nobody", logo)
        assertNull(fleet.thumbnail("nobody"))
        fleet.thumbnail("p1", ByteArray(MAX_THUMB_BYTES + 1))
        assertEquals(3, fleet.thumbnail("p1")!!.size)
    }

    @Test
    fun aRestartedHubNeverReusesAPicturesAddress() {
        // Browsers keep a picture by its address (?v=version) for an hour: a hub restarted
        // meanwhile must not hand the same version to a different picture.
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)
        val before = Fleet().also { it.tvConnected(TvHello("p1", "onn", "1"), Quiet()); it.thumbnail("p1", jpeg) }
            .snapshot().single().thumbVersion
        Thread.sleep(5)
        val after = Fleet().also { it.tvConnected(TvHello("p1", "onn", "1"), Quiet()); it.thumbnail("p1", jpeg) }
            .snapshot().single().thumbVersion
        assertTrue(after > before, "$after after a restart, $before before")
    }
}
