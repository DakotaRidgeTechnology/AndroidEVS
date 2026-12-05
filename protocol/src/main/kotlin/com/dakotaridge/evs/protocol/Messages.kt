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

    @Serializable @SerialName("assign_tv")
    data class AssignTv(val tvId: String, val name: String, val zone: Zone?) : Message

    // ---- hub -> TV ----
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

    /** Wake (TV on, input switched to the box) or sleep (TV standby). */
    @Serializable @SerialName("power")
    data class Power(val on: Boolean) : Message

    // ---- hub -> controller ----
    @Serializable @SerialName("fleet")
    data class Fleet(val tvs: List<TvStatus>) : Message

    @Serializable @SerialName("schedules")
    data class Schedules(val schedules: List<PowerSchedule>) : Message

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
