package com.dakotaridge.evs.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Every message on the hub WebSocket (`/ws`). The first message on a connection says
 * who is connecting: [TvConnect] or [ControllerConnect].
 */
@Serializable
sealed interface Message {
    // ---- TV -> hub ----
    @Serializable @SerialName("tv_connect")
    data class TvConnect(val hello: TvHello) : Message

    @Serializable @SerialName("status_report")
    data class StatusReport(val playback: PlaybackState) : Message

    /** A small JPEG of what this TV's screen shows now, for the tablet's tiles. */
    @Serializable @SerialName("thumbnail")
    data class Thumbnail(val jpegBase64: String) : Message

    // ---- controller -> hub ----
    @Serializable @SerialName("controller_connect")
    data class ControllerConnect(val name: String) : Message

    /** Show [source] on [target]. With [synced], every TV starts on the same hub-clock instant. */
    @Serializable @SerialName("send_content")
    data class SendContent(
        val target: Target,
        val source: MediaSource,
        val synced: Boolean = true,
        val loop: Boolean = false,
    ) : Message

    /** Show on [to] whatever [fromTvId] is playing now, from its current position. */
    @Serializable @SerialName("move_content")
    data class MoveContent(val fromTvId: String, val to: Target, val stopSource: Boolean) : Message

    @Serializable @SerialName("stop")
    data class Stop(val target: Target) : Message

    /** Turn displays on or off now (HDMI-CEC via the box). */
    @Serializable @SerialName("set_power")
    data class SetPower(val target: Target, val on: Boolean) : Message

    /** Replace all power schedules. */
    @Serializable @SerialName("set_schedules")
    data class SetSchedules(val schedules: List<PowerSchedule>) : Message

    /** Rename a TV and put it in a zone (null: unassigned), at the end of that zone. */
    @Serializable @SerialName("assign_tv")
    data class AssignTv(val tvId: String, val name: String, val zone: String?) : Message

    // ---- controller -> hub: editing the setup ----
    /**
     * Replace the zone list: add, rename, reorder or delete zones. TVs in a deleted zone
     * become unassigned and its schedule is dropped.
     */
    @Serializable @SerialName("save_zones")
    data class SaveZones(val zones: List<ZoneInfo>) : Message

    /** Put exactly these TVs, in this order, in [zone] (null: unassigned). Others keep their place. */
    @Serializable @SerialName("arrange_zone")
    data class ArrangeZone(val zone: String?, val tvIds: List<String>) : Message

    /**
     * Remove a TV from the setup. An offline TV disappears; one still plugged in comes back
     * as a new, unassigned TV the next time it connects.
     */
    @Serializable @SerialName("forget_tv")
    data class ForgetTv(val tvId: String) : Message

    /** Recall a saved scene: every screen in it shows what was saved. */
    @Serializable @SerialName("recall_scene")
    data class RecallScene(val id: String) : Message

    /** Save what every screen shows now as a scene called [name] (replacing [id] if given). */
    @Serializable @SerialName("save_scene")
    data class SaveScene(val name: String, val id: String? = null) : Message

    /** Volume up/down a step (TV, over HDMI-CEC), or mute/unmute ([steps] for up/down). */
    @Serializable @SerialName("set_volume")
    data class SetVolume(val target: Target, val change: VolumeChange, val steps: Int = 1) : Message

    /** Show the TV's name in large type on its screen for a few seconds, to find it in the room. */
    @Serializable @SerialName("identify")
    data class Identify(val tvId: String) : Message

    /**
     * Open a streaming app ([StreamingApps], by package) on [target]'s boxes, or with a null
     * [app] bring the EVS player back in front.
     */
    @Serializable @SerialName("open_app")
    data class OpenApp(val target: Target, val app: String?) : Message

    /** Add or change ([Welcome.id] given) a welcome. */
    @Serializable @SerialName("save_welcome")
    data class SaveWelcome(val welcome: Welcome) : Message

    /** Take a welcome down (or cancel it before it starts). */
    @Serializable @SerialName("delete_welcome")
    data class DeleteWelcome(val id: String) : Message

    // ---- hub -> TV ----
    /** Show [text] (and [subtitle]) over everything; null [text]: take it down. */
    @Serializable @SerialName("show_welcome")
    data class ShowWelcome(val text: String?, val subtitle: String? = null) : Message
    /**
     * When tablets may update themselves from the hub (hub to tablets): from [fromMinute] to
     * [toMinute], minutes after midnight on the tablet's clock; may run past midnight.
     */
    @Serializable @SerialName("tablet_updates")
    data class TabletUpdates(val fromMinute: Int = 22 * 60, val toMinute: Int = 5 * 60) : Message {
        /** Is [minute] (after midnight) inside the window? */
        fun includes(minute: Int): Boolean =
            if (fromMinute <= toMinute) minute in fromMinute until toMinute else minute >= fromMinute || minute < toMinute
    }

    /** "Update tablets now" on the admin page (hub to tablets): install the hub's tablet app now. */
    @Serializable @SerialName("update_tablet_app")
    data object UpdateTabletApp : Message

    /** Restart the box (hub to TV; only from the admin page). Needs full kiosk on the box. */
    @Serializable @SerialName("reboot")
    data object Reboot : Message

    /** Open [app] ([StreamingApps]) in front of the player; null: the player back in front. */
    @Serializable @SerialName("launch_app")
    data class LaunchApp(val app: String?) : Message

    /** Start [source] at [startPositionMs] when the hub clock reads [startAtHubMs]. */
    @Serializable @SerialName("play")
    data class Play(
        val source: MediaSource,
        val startAtHubMs: Long,
        val startPositionMs: Long = 0,
        val loop: Boolean = false,
    ) : Message

    @Serializable @SerialName("stop_playback")
    data object StopPlayback : Message

    /** Show this TV's [name] and [zone] over everything for [seconds]. */
    @Serializable @SerialName("show_identity")
    data class ShowIdentity(val name: String, val zone: String?, val seconds: Int = 10) : Message

    /** This TV's name and zone name, shown small on its standby screen. Sent on connect and on change. */
    @Serializable @SerialName("placement")
    data class Placement(val name: String, val zone: String?) : Message

    /**
     * How guests share to this TV: the guest page's address and today's code, shown on the
     * standby screen. Null [code]: guests can't share here. Sent on connect and on change.
     */
    @Serializable @SerialName("guest_info")
    data class GuestInfo(val host: String?, val code: String?, val airplay: String? = null) : Message

    /**
     * Colours, as "#rrggbb": [accent] for highlights, [background] behind the default standby
     * screen and the guest page. Set on the admin page. Sent on connect and on change.
     */
    /**
     * Whether the HDMI input at [path] has a picture (hub -> TVs showing it, every second).
     * Capture cards keep sending frames (black) and noise with no cable in; the hub looks at
     * the picture and says so, and the screens show "No signal" and mute.
     */
    @Serializable @SerialName("live_signal")
    data class LiveSignal(val path: String, val signal: Boolean) : Message

    /**
     * Live video in step across screens (hub -> TV, on connecting): each screen holds frames
     * until [targetMs] after they arrive, so every screen shows the same frame together.
     * 0 = off (each shows frames as soon as it can).
     */
    @Serializable @SerialName("live_sync")
    data class LiveSync(val targetMs: Int) : Message {
        companion object { const val DEFAULT_MS = 200 }
    }

    @Serializable @SerialName("theme")
    data class Theme(val accent: String = "#2563eb", val background: String = "#0b1120") : Message

    /** Sound on this TV: see [VolumeChange]. */
    @Serializable @SerialName("volume")
    data class Volume(val change: VolumeChange, val steps: Int = 1) : Message

    /** Wake (TV on, input switched to the box) or sleep (TV standby). */
    @Serializable @SerialName("power")
    data class Power(val on: Boolean) : Message

    // ---- hub -> controller ----
    @Serializable @SerialName("fleet")
    data class Fleet(val tvs: List<TvStatus>) : Message

    @Serializable @SerialName("schedules")
    data class Schedules(val schedules: List<PowerSchedule>) : Message

    /** The zone list, in display order. Sent on connect and whenever it changes. */
    @Serializable @SerialName("zones")
    data class Zones(val zones: List<ZoneInfo>) : Message

    /**
     * The hub's video library (uploaded on the admin page), in its order, and its playlists.
     * Sent to tablets and TVs (which keep copies of the videos) on connect and on change.
     */
    @Serializable @SerialName("library")
    data class Library(val videos: List<LibraryVideo>, val playlists: List<PlaylistInfo> = emptyList()) : Message

    /** The saved scenes, for the tablet's Scenes list. Sent on connect and on change. */
    @Serializable @SerialName("scenes")
    data class Scenes(val scenes: List<Scene>) : Message

    /** The hub's HDMI inputs (capture cards plugged in now), for the tablet's input picker. */
    @Serializable @SerialName("inputs")
    data class Inputs(val inputs: List<InputInfo>) : Message

    /** The presentations uploaded on the admin page. Sent on connect and on change. */
    @Serializable @SerialName("presentations")
    data class Presentations(val presentations: List<Presentation>) : Message

    /** The welcomes on now or to come. Sent on connect and on change. */
    @Serializable @SerialName("welcomes")
    data class Welcomes(val welcomes: List<Welcome>) : Message

    // ---- hub -> TVs and controllers ----
    /** The current standby screen; null means the built-in default. Sent on connect and on change. */
    @Serializable @SerialName("standby")
    data class Standby(val info: StandbyInfo?) : Message

    // ---- either direction ----
    @Serializable @SerialName("clock_ping")
    data class ClockPing(val clientSentMs: Long) : Message

    @Serializable @SerialName("clock_pong")
    data class ClockPong(val clientSentMs: Long, val hubMs: Long) : Message

    @Serializable @SerialName("error")
    data class Error(val message: String) : Message
}

val EvsJson: Json = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun Message.encode(): String = EvsJson.encodeToString(Message.serializer(), this)
fun decodeMessage(text: String): Message = EvsJson.decodeFromString(Message.serializer(), text)
