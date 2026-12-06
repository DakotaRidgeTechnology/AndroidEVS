package com.dakotaridge.evs.hub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveEncoderTest {
    @Test
    fun profileComesFromTheEnvironment() {
        fun x264(vararg kv: Pair<String, String>) = LiveEncoder.fromEnv { k -> kv.toMap()[k] }.x264()
        assertTrue(x264().endsWith("profile=constrained-baseline"), "baseline unless set")
        assertTrue(x264("EVS_LIVE_PROFILE" to "HIGH").endsWith("profile=high"))
        assertTrue(x264("EVS_LIVE_PROFILE" to "main").endsWith("profile=main"))
        assertTrue(x264("EVS_LIVE_PROFILE" to "bogus").endsWith("profile=constrained-baseline"))
        val e = x264("EVS_LIVE_PRESET" to "fast", "EVS_LIVE_BITRATE" to "20000")
        assertTrue("speed-preset=fast " in e && "bitrate=20000 " in e && "sliced-threads=false" in e, e)
        assertEquals(10_000, LiveEncoder.fromEnv { null }.bitrateKbps)
    }
}
