package com.dakotaridge.evs.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProtocolTest {
    @Test
    fun messagesRoundTripWithTypeTag() {
        val msg = Message.SendContent(Target.InZone(Zones.PERIMETER), MediaSource.HubFile("reel.mp4"), loop = true)
        val text = msg.encode()
        assertTrue("\"type\":\"send_content\"" in text, text)
        assertTrue("\"zone\":\"perimeter\"" in text, text)
        assertEquals(msg, decodeMessage(text))
    }

    @Test
    fun clockSyncPrefersLowLatencySamples() {
        val sync = ClockSync()
        // True offset is +5000 ms. Fast pings are symmetric; one slow ping is lopsided.
        sync.addSample(sentMs = 1_000, hubMs = 6_010, receivedMs = 1_020)
        sync.addSample(sentMs = 2_000, hubMs = 7_012, receivedMs = 2_024)
        sync.addSample(sentMs = 3_000, hubMs = 8_400, receivedMs = 3_500)
        assertTrue(sync.offsetMs in 4_995..5_005, "offset was ${sync.offsetMs}")
        assertEquals(15_000, sync.hubNow(10_000))
    }
}
