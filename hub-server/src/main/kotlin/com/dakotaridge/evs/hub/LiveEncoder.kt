package com.dakotaridge.evs.hub

/**
 * How the hub encodes live video for the screens (AirPlay and HDMI inputs). WebRTC on the
 * boxes wants constrained-baseline H.264; within that, quality is the bitrate and how hard
 * x264 works ([preset]: ultrafast, superfast, veryfast, faster, fast...). The defaults suit a
 * small server with a few streams at once; set in /etc/evs/hub.env:
 *   EVS_LIVE_BITRATE=10000      kbit/s per stream
 *   EVS_LIVE_PRESET=veryfast    slower presets look better and use more CPU
 */
data class LiveEncoder(val bitrateKbps: Int = 10_000, val preset: String = "veryfast", val fps: Int = 30) {
    /** The x264 part of a GStreamer pipeline, from raw video to H.264 for the relay. */
    fun x264(): String =
        "x264enc tune=zerolatency speed-preset=$preset bitrate=$bitrateKbps vbv-buf-capacity=1000 key-int-max=${fps * 2} " +
            "! video/x-h264,profile=constrained-baseline"

    companion object {
        private val presets = setOf("ultrafast", "superfast", "veryfast", "faster", "fast", "medium")
        fun fromEnv(env: (String) -> String? = System::getenv) = LiveEncoder(
            bitrateKbps = env("EVS_LIVE_BITRATE")?.toIntOrNull()?.coerceIn(1_000, 40_000) ?: 10_000,
            preset = env("EVS_LIVE_PRESET")?.takeIf { it in presets } ?: "veryfast",
        )
    }
}
