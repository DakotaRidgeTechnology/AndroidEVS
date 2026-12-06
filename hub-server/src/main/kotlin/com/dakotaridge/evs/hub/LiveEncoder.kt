package com.dakotaridge.evs.hub

/**
 * How the hub encodes live video for the screens (AirPlay and HDMI inputs). WebRTC on the
 * boxes wants constrained-baseline H.264; within that, quality is the bitrate and how hard
 * x264 works ([preset]: ultrafast, superfast, veryfast, faster, fast...). The defaults suit a
 * small server with a few streams at once; set in /etc/evs/hub.env:
 *   EVS_LIVE_BITRATE=10000      kbit/s per stream
 *   EVS_LIVE_PRESET=veryfast    slower presets look better and use more CPU
 *   EVS_LIVE_PROFILE=baseline   or main / high: better pictures at the same bitrate (CABAC,
 *                               and with high 8x8 transforms), if the screens' decoders take
 *                               it over WebRTC. Never B-frames (zerolatency), which WebRTC
 *                               can't play.
 */
data class LiveEncoder(val bitrateKbps: Int = 10_000, val preset: String = "veryfast", val fps: Int = 30, val profile: String = "constrained-baseline") {
    /** The x264 part of a GStreamer pipeline, from raw video to H.264 for the relay. */
    fun x264(): String =
        // One slice per frame (sliced-threads=false; zerolatency would cut each frame into one
        // slice per core): the TV boxes' decoders smeared multi-slice frames until the next
        // keyframe. Four frame threads cost ~3 frames (0.1 s) of delay and keep the speed.
        "x264enc tune=zerolatency speed-preset=$preset bitrate=$bitrateKbps vbv-buf-capacity=300 key-int-max=${fps * 2} " +
            "sliced-threads=false threads=4 " +
            "! video/x-h264,profile=$profile"

    companion object {
        private val presets = setOf("ultrafast", "superfast", "veryfast", "faster", "fast", "medium")
        fun fromEnv(env: (String) -> String? = System::getenv) = LiveEncoder(
            bitrateKbps = env("EVS_LIVE_BITRATE")?.toIntOrNull()?.coerceIn(1_000, 40_000) ?: 10_000,
            preset = env("EVS_LIVE_PRESET")?.takeIf { it in presets } ?: "veryfast",
            profile = when (env("EVS_LIVE_PROFILE")?.lowercase()) {
                "main" -> "main"
                "high" -> "high"
                else -> "constrained-baseline"
            },
        )
    }
}
