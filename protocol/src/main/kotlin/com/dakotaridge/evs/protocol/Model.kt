package com.dakotaridge.evs.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The three physical areas of the office. A TV belongs to at most one zone. */
@Serializable
enum class Zone(val label: String) {
    @SerialName("conference_room") CONFERENCE_ROOM("Conference room"),
    @SerialName("front_desk") FRONT_DESK("Front desk"),
    @SerialName("perimeter") PERIMETER("Perimeter"),
}

/** Who a command is aimed at. */
@Serializable
sealed interface Target {
    @Serializable @SerialName("tv")
    data class Tv(val tvId: String) : Target

    @Serializable @SerialName("tvs")
    data class Tvs(val tvIds: List<String>) : Target

    @Serializable @SerialName("zone")
    data class InZone(val zone: Zone) : Target

    @Serializable @SerialName("all")
    data object All : Target
}

/** What to show. Only [HubFile] and [StreamUrl] can be frame-synced across TVs. */
@Serializable
sealed interface MediaSource {
    val title: String

    /** A file in the hub's media library, served at /media/{path}. */
    @Serializable @SerialName("hub_file")
    data class HubFile(val path: String, override val title: String = path) : MediaSource

    /** A direct video URL (MP4, HLS, DASH). */
    @Serializable @SerialName("stream_url")
    data class StreamUrl(val url: String, override val title: String = url) : MediaSource

    /** A YouTube video, shown through YouTube's embedded player. Best-effort sync only. */
    @Serializable @SerialName("youtube")
    data class YouTube(val videoId: String, override val title: String = "YouTube $videoId") : MediaSource

    /** A web page shown full screen. */
    @Serializable @SerialName("web_page")
    data class WebPage(val url: String, override val title: String = url) : MediaSource
}

/** Identity a TV reports when it connects. Name and zone are assigned on the hub. */
@Serializable
data class TvHello(
    val deviceId: String,
    val model: String,
    val appVersion: String,
)

@Serializable
data class PlaybackState(
    val source: MediaSource? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    /** Hub clock time at which [positionMs] was measured. */
    val atHubMs: Long = 0,
    /** Set when something other than our app is in front, e.g. a guest is casting. */
    val externalActivity: String? = null,
    /** The box is awake. Asleep normally means the TV was put in standby over HDMI-CEC. */
    val displayOn: Boolean = true,
)

/** The hub's view of one TV, as sent to controllers. */
@Serializable
data class TvStatus(
    val tvId: String,
    val name: String,
    val zone: Zone?,
    val online: Boolean,
    val model: String = "",
    val playback: PlaybackState = PlaybackState(),
)

/** The company standby screen (logo image or looping video) shown when nothing is playing. */
@Serializable
data class StandbyInfo(
    /** Content hash; changes whenever a new file is uploaded. */
    val version: String,
    val kind: Kind,
    val contentType: String,
    val sizeBytes: Long,
    val fileName: String,
) {
    @Serializable
    enum class Kind { @SerialName("image") IMAGE, @SerialName("video") VIDEO }

    /** Path on the hub; versioned so caches never serve an old logo. */
    val path: String get() = "/standby/$version"

    companion object {
        val allowedTypes = mapOf(
            "image/png" to Kind.IMAGE, "image/jpeg" to Kind.IMAGE, "image/webp" to Kind.IMAGE,
            "video/mp4" to Kind.VIDEO, "video/webm" to Kind.VIDEO,
        )
        const val MAX_BYTES = 500L * 1024 * 1024
    }
}

/**
 * Turns displays on and off at set times (hub local time), e.g. perimeter on 07:30,
 * off 18:30 on weekdays. Uses HDMI-CEC through the box: box sleep = TV standby,
 * box wake = TV on and switched to the box's input.
 */
@Serializable
data class PowerSchedule(
    val id: String,
    val target: Target,
    /** "HH:mm", 24-hour. */
    val onAt: String,
    val offAt: String,
    /** ISO days, 1 = Monday ... 7 = Sunday. */
    val days: Set<Int> = setOf(1, 2, 3, 4, 5),
    val enabled: Boolean = true,
)
