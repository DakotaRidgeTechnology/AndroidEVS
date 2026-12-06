package com.dakotaridge.evs.hub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RelayBitrateTest {
    private val answer = listOf(
        "v=0", "o=- 1 1 IN IP4 0.0.0.0", "s=-", "t=0 0",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111", "a=rtpmap:111 opus/48000/2", "a=fmtp:111 minptime=10;useinbandfec=1",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 97 98", "a=mid:1",
        "a=rtpmap:96 H264/90000", "a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f",
        "a=rtpmap:97 rtx/90000", "a=fmtp:97 apt=96",
        "a=rtpmap:98 VP8/90000", "a=rtcp-fb:98 nack", "",
    ).joinToString("\r\n")

    @Test
    fun everyVideoCodecGetsTheBitrateAndNothingElseChanges() {
        val out = Relay.withBitrate(answer, 6000, 3000, 8000).split("\r\n")
        val extra = "x-google-start-bitrate=6000;x-google-min-bitrate=3000;x-google-max-bitrate=8000"
        assertTrue("a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42e01f;$extra" in out)
        assertTrue("a=fmtp:98 $extra" in out, "a codec without an fmtp line gets one")
        assertTrue("a=fmtp:97 apt=96" in out, "rtx untouched")
        assertTrue("a=fmtp:111 minptime=10;useinbandfec=1" in out, "audio untouched")
        assertEquals("", out.last(), "still ends with a line break")
        assertEquals(answer.split("\r\n").size + 1, out.size)
    }
}
