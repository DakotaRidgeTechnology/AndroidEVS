package com.dakotaridge.evs.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * An area of the office, e.g. "Perimeter". Zones are edited from the tablet; the list order
 * is the order the tablet shows them in. A TV belongs to at most one zone.
 */
@Serializable
data class ZoneInfo(
    /** Stable id, kept when the zone is renamed. */
    val id: String,
    val name: String,
    /**
     * Guests may share to this zone from the guest page. Null (never set): on for
     * Perimeter and Conference room, off elsewhere.
     */
    val guests: Boolean? = null,
) {
    val guestsAllowed: Boolean get() = guests ?: (id == Zones.PERIMETER || id == Zones.CONFERENCE_ROOM)
}

/** The zones a new hub starts with: the office as first installed. */
object Zones {
    const val PERIMETER = "perimeter"
    const val FRONT_DESK = "front_desk"
    const val CONFERENCE_ROOM = "conference_room"
    val defaults = listOf(
        ZoneInfo(PERIMETER, "Perimeter"),
        ZoneInfo(FRONT_DESK, "Front desk"),
        ZoneInfo(CONFERENCE_ROOM, "Conference room"),
    )

    /** A new id for a zone called [name], unlike any in [existing]. */
    fun newId(name: String, existing: Collection<String>): String {
        val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "zone" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in existing }
    }
}

/** Who a command is aimed at. */
@Serializable
sealed interface Target {
    @Serializable @SerialName("tv")
    data class Tv(val tvId: String) : Target

    @Serializable @SerialName("tvs")
    data class Tvs(val tvIds: List<String>) : Target

    /** Every TV in the zone with id [zone]. */
    @Serializable @SerialName("zone")
    data class InZone(val zone: String) : Target

    @Serializable @SerialName("all")
    data object All : Target
}

/** What to show. Only [HubFile] and [StreamUrl] can be frame-synced across TVs. */
@Serializable
sealed interface MediaSource {
    val title: String

    /** A file in the hub's media library, served at /media/{path}. */
    @Serializable @SerialName("hub_file")
    data class HubFile(
        val path: String,
        override val title: String = path,
        /** Shown over the video: the project's name and a QR code (library videos). */
        val overlay: Overlay? = null,
    ) : MediaSource

    /**
     * Library videos one after another, round and round. Screens showing the same playlist
     * stay in step: with every item's length known, the hub clock says which item and where.
     */
    @Serializable @SerialName("playlist")
    data class Playlist(val id: String, override val title: String, val items: List<PlaylistItem>) : MediaSource

    /** A direct video URL (MP4, HLS, DASH). */
    @Serializable @SerialName("stream_url")
    data class StreamUrl(val url: String, override val title: String = url) : MediaSource

    /** A YouTube video, shown through YouTube's embedded player. Best-effort sync only. */
    @Serializable @SerialName("youtube")
    data class YouTube(val videoId: String, override val title: String = "YouTube $videoId") : MediaSource

    /** A photo in the hub's media library (e.g. a guest upload), shown full screen. */
    @Serializable @SerialName("hub_image")
    data class HubImage(val path: String, override val title: String = path) : MediaSource

    /**
     * A live stream on the hub's relay (a guest's shared screen, AirPlay), played with the
     * relay's WebRTC page at http://<hub>:[port]/[path]/. Live, so every TV is ~0.5 s behind.
     */
    @Serializable @SerialName("live_stream")
    data class LiveStream(
        val path: String,
        val port: Int = 8889,
        override val title: String = "Shared screen",
        /** A second relay path with the stream's sound, played alongside (AirPlay). */
        val soundPath: String? = null,
    ) : MediaSource

    /** A web page shown full screen. */
    @Serializable @SerialName("web_page")
    data class WebPage(val url: String, override val title: String = url) : MediaSource

    /**
     * Page [page] (from 1) of a [Presentation], shown full screen. The tablet sends the
     * presentation and page; the hub fills in [path] (under /media), [pages] and [title].
     */
    @Serializable @SerialName("slide")
    data class Slide(
        val deckId: String,
        val page: Int = 1,
        val pages: Int = 0,
        val path: String = "",
        override val title: String = "",
    ) : MediaSource
}

/** A presentation uploaded on the admin page (a PDF, or images): pages shown one at a time. */
@Serializable
data class Presentation(val id: String, val name: String, val pages: Int)

/**
 * A welcome on screens ("Welcome, the Johnson family"): over everything on [target] from
 * [startAtMs] (null: now) until [endAtMs] (wall-clock times, ms since 1970).
 */
@Serializable
data class Welcome(
    val id: String = "",
    val text: String,
    /** A smaller line under it, e.g. "Your 2:00 design review". */
    val subtitle: String? = null,
    val target: Target,
    val startAtMs: Long? = null,
    val endAtMs: Long,
)

/** A video in a [MediaSource.Playlist]: a hub file and its length (0: not known). */
@Serializable
data class PlaylistItem(val path: String, val title: String, val durationMs: Long = 0, val overlay: Overlay? = null) {
    val source: MediaSource.HubFile get() = MediaSource.HubFile(path, title, overlay)
}

/** Over a library video, in a corner: a caption (e.g. the project's name) and a QR code for [link]. */
@Serializable
data class Overlay(val caption: String? = null, val link: String? = null)

/** Identity a TV reports when it connects. Name and zone are assigned on the hub. */
@Serializable
data class TvHello(
    val deviceId: String,
    val model: String,
    val appVersion: String,
    /** Name and zone given at provisioning; the hub uses them only for a TV it doesn't know yet. */
    val suggestedName: String? = null,
    val suggestedZone: String? = null,
    /** The [StreamingApps] installed and enabled on this box (package names). */
    val apps: List<String> = emptyList(),
    /** The player is device owner (full kiosk), so it can restart the box itself. */
    val fullKiosk: Boolean = false,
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
    /** While showing a live stream: what the box receives and draws, e.g. "1920x1080 30fps, 9.8 Mbit/s". */
    val liveStats: String? = null,
    /** This screen's sound is off (Mute on the tablet or admin page). */
    val muted: Boolean = false,
)

/** The hub's view of one TV, as sent to controllers. */
@Serializable
data class TvStatus(
    val tvId: String,
    val name: String,
    /** Zone id, or null when not assigned yet. */
    val zone: String?,
    val online: Boolean,
    val model: String = "",
    val playback: PlaybackState = PlaybackState(),
    /** Place within its zone, left to right. */
    val position: Int = 0,
    /** Changes when the TV sends a new picture of its screen (GET /api/thumb/<tvId>); 0: none yet. */
    val thumbVersion: Long = 0,
    /** The [StreamingApps] this box can open (package names), as it said on connecting. */
    val apps: List<String> = emptyList(),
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

/** A video in the hub's library: show it with [source], a hub file at [path]. */
@Serializable
data class LibraryVideo(
    val id: String,
    val title: String,
    val path: String,
    val sizeBytes: Long = 0,
    val durationMs: Long = 0,
    val overlay: Overlay? = null,
) {
    val source: MediaSource.HubFile get() = MediaSource.HubFile(path, title, overlay)
}

/** A playlist of library videos, by id, in order. */
@Serializable
data class PlaylistInfo(val id: String, val name: String, val videoIds: List<String>)

/**
 * What every screen shows, saved under a name ("Client presentation") and recalled with
 * one tap or at set times. Screens not listed are left as they are.
 */
@Serializable
data class Scene(val id: String, val name: String, val screens: List<SceneScreen> = emptyList())

/** One screen in a [Scene]: [source] on a loop, or the standby screen when null. */
@Serializable
data class SceneScreen(val tvId: String, val source: MediaSource? = null, val loop: Boolean = true)

/** Recall [sceneId] at [at] ("HH:mm", hub local time) on [days] (ISO, 1 = Monday). */
@Serializable
data class SceneSchedule(
    val id: String,
    val sceneId: String,
    val at: String,
    val days: Set<Int> = setOf(1, 2, 3, 4, 5),
    val enabled: Boolean = true,
)

/** Sound: TV volume up or down a step (HDMI-CEC), or this screen's sound off or on. */
@Serializable
enum class VolumeChange { @SerialName("up") UP, @SerialName("down") DOWN, @SerialName("mute") MUTE, @SerialName("unmute") UNMUTE }

/** An HDMI input on the hub; shown on screens as [source]. */
@Serializable
data class InputInfo(val id: String, val name: String, val port: Int = 8889) {
    val source: MediaSource.LiveStream get() = MediaSource.LiveStream(id, port, name)
}

/**
 * Streaming apps a screen can be switched to from the tablet (Netflix and the like play only
 * in their own apps: the hub can't carry them). Only these can be opened, nothing else.
 */
object StreamingApps {
    @Serializable
    data class App(val id: String, val name: String)

    val all = listOf(
        App("com.netflix.ninja", "Netflix"),
        App("com.amazon.amazonvideo.livingroom", "Prime Video"),
        App("com.google.android.youtube.tvunplugged", "YouTube TV"),
        App("com.google.android.youtube.tv", "YouTube"),
    )

    fun name(id: String): String = all.firstOrNull { it.id == id }?.name ?: id
    fun known(id: String): Boolean = all.any { it.id == id }
}
