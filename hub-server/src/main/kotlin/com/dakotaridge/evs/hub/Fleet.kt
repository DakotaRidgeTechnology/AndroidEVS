package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.PowerSchedule
import kotlinx.serialization.builtins.ListSerializer
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zone
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

/**
 * The hub's reference clock: wall time at start-up, then advanced by the monotonic
 * clock, so OS time corrections never jump the time every TV is syncing to.
 */
object MonotonicClock {
    private val epochAtStart = System.currentTimeMillis()
    private val nanosAtStart = System.nanoTime()
    fun now(): Long = epochAtStart + (System.nanoTime() - nanosAtStart) / 1_000_000
}

/** Something the hub can send messages to: a connected TV or controller. */
fun interface Peer {
    fun send(message: Message)
}

@Serializable
data class Assignment(val name: String, val zone: Zone?)

/**
 * The hub's state: which TVs exist, what they are playing, and who is watching.
 * All methods are synchronized; the fleet is small and updates are rare.
 */
class Fleet(
    private val assignmentsFile: File? = null,
    private val schedulesFile: File? = assignmentsFile?.let { File(it.parentFile, "power-schedules.json") },
    private val clock: () -> Long = MonotonicClock::now,
    /** How far ahead a synced start is scheduled, so every TV can buffer first. */
    private val syncLeadMs: Long = 2_000,
) {
    private class TvEntry(var status: TvStatus, var peer: Peer?, var lastSeen: Long)

    private val tvs = LinkedHashMap<String, TvEntry>()

    /** Display power schedules; persisted and pushed to controllers. */
    var schedules: List<PowerSchedule> = schedulesFile?.takeIf { it.exists() }?.let {
        runCatching { EvsJson.decodeFromString(ListSerializer(PowerSchedule.serializer()), it.readText()) }.getOrNull()
    } ?: emptyList()
        private set

    /** Current standby screen, pushed to every TV and controller on connect and on change. */
    var standby: StandbyInfo? = null
        @Synchronized set(value) {
            field = value
            val msg = Message.Standby(value)
            tvs.values.forEach { it.peer?.send(msg) }
            controllers.forEach { it.send(msg) }
        }
    private val controllers = LinkedHashSet<Peer>()
    private val assignments = HashMap<String, Assignment>()
    private val assignmentsSerializer = MapSerializer(String.serializer(), Assignment.serializer())

    init {
        assignmentsFile?.takeIf { it.exists() }?.let { file ->
            assignments += EvsJson.decodeFromString(assignmentsSerializer, file.readText())
            for ((id, a) in assignments) {
                tvs[id] = TvEntry(TvStatus(id, a.name, a.zone, online = false), null, 0)
            }
        }
    }

    fun now(): Long = clock()

    @Synchronized
    fun snapshot(): List<TvStatus> =
        tvs.values.map { it.status }.sortedWith(compareBy({ it.zone?.ordinal ?: Int.MAX_VALUE }, { it.name }))

    @Synchronized
    fun tvConnected(hello: TvHello, peer: Peer) {
        val a = assignments[hello.deviceId]
        val prev = tvs[hello.deviceId]?.status
        val status = TvStatus(
            tvId = hello.deviceId,
            name = a?.name ?: prev?.name ?: "New TV ${hello.deviceId.takeLast(4)}",
            zone = a?.zone,
            online = true,
            model = hello.model,
        )
        tvs[hello.deviceId] = TvEntry(status, peer, now())
        peer.send(Message.Standby(standby))
        broadcastFleet()
    }

    @Synchronized
    fun tvDisconnected(tvId: String, peer: Peer) {
        val entry = tvs[tvId] ?: return
        if (entry.peer !== peer) return // a newer connection already replaced this one
        entry.peer = null
        entry.status = entry.status.copy(online = false)
        broadcastFleet()
    }

    @Synchronized
    fun statusReport(tvId: String, playback: PlaybackState) {
        val entry = tvs[tvId] ?: return
        entry.lastSeen = now()
        entry.status = entry.status.copy(playback = playback, online = entry.peer != null)
        broadcastFleet()
    }

    /**
     * TVs report every second. One silent for [maxSilenceMs] is shown offline right away,
     * instead of when its dead connection finally times out (up to ~45 s).
     */
    @Synchronized
    fun expireSilent(maxSilenceMs: Long = 5_000) {
        var changed = false
        for (e in tvs.values) {
            if (e.status.online && now() - e.lastSeen > maxSilenceMs) {
                e.status = e.status.copy(online = false); changed = true
            }
        }
        if (changed) broadcastFleet()
    }

    @Synchronized
    fun controllerConnected(peer: Peer) {
        controllers += peer
        peer.send(Message.Fleet(snapshot()))
        peer.send(Message.Standby(standby))
        peer.send(Message.Schedules(schedules))
    }

    @Synchronized
    fun controllerDisconnected(peer: Peer) {
        controllers -= peer
    }

    @Synchronized
    fun resolve(target: Target): List<String> = when (target) {
        is Target.Tv -> listOfNotNull(target.tvId.takeIf { it in tvs })
        is Target.Tvs -> target.tvIds.filter { it in tvs }
        is Target.InZone -> tvs.values.filter { it.status.zone == target.zone }.map { it.status.tvId }
        Target.All -> tvs.keys.toList()
    }

    /** Handle a command from a controller. Returns an error message, or null on success. */
    @Synchronized
    fun handleControl(msg: Message): String? {
        when (msg) {
            is Message.SendContent -> {
                val ids = online(resolve(msg.target)) ?: return "No online TVs match that target"
                val startAt = if (msg.synced) now() + syncLeadMs else now()
                ids.forEach { tvs[it]!!.peer!!.send(Message.Play(msg.source, startAt, 0, msg.loop)) }
            }
            is Message.MoveContent -> {
                val from = tvs[msg.fromTvId]?.status ?: return "Unknown TV ${msg.fromTvId}"
                val source = from.playback.source ?: return "${from.name} is not playing anything"
                val ids = online(resolve(msg.to).filter { it != msg.fromTvId }) ?: return "No online TVs match that target"
                val startAt = now() + syncLeadMs
                val position = from.playback.positionAt(startAt)
                ids.forEach { tvs[it]!!.peer!!.send(Message.Play(source, startAt, position)) }
                if (msg.stopSource) tvs[msg.fromTvId]?.peer?.send(Message.StopPlayback)
            }
            is Message.Stop -> {
                online(resolve(msg.target))?.forEach { tvs[it]!!.peer!!.send(Message.StopPlayback) }
            }
            is Message.SetPower -> setPower(msg.target, msg.on) ?: return "No online TVs match that target"
            is Message.SetSchedules -> {
                val bad = msg.schedules.firstOrNull { PowerScheduler.parse(it.onAt) == null || PowerScheduler.parse(it.offAt) == null }
                if (bad != null) return "Times must be HH:mm (got ${bad.onAt} / ${bad.offAt})"
                schedules = msg.schedules
                schedulesFile?.let { f -> f.parentFile?.mkdirs(); f.writeText(EvsJson.encodeToString(ListSerializer(PowerSchedule.serializer()), schedules)) }
                controllers.forEach { it.send(Message.Schedules(schedules)) }
            }
            is Message.AssignTv -> {
                val entry = tvs[msg.tvId] ?: return "Unknown TV ${msg.tvId}"
                assignments[msg.tvId] = Assignment(msg.name, msg.zone)
                entry.status = entry.status.copy(name = msg.name, zone = msg.zone)
                saveAssignments()
                broadcastFleet()
            }
            else -> return "Not a controller command: ${msg::class.simpleName}"
        }
        return null
    }

    /** Send power on/off to the online TVs in [target]. Returns how many, or null for none. */
    @Synchronized
    fun setPower(target: Target, on: Boolean): Int? {
        val ids = online(resolve(target)) ?: return null
        ids.forEach { tvs[it]!!.peer!!.send(Message.Power(on)) }
        return ids.size
    }

    private fun online(ids: List<String>): List<String>? =
        ids.filter { tvs[it]?.peer != null }.ifEmpty { null }

    private fun PlaybackState.positionAt(hubMs: Long): Long =
        if (playing) positionMs + (hubMs - atHubMs).coerceAtLeast(0) else positionMs

    private fun broadcastFleet() {
        val msg = Message.Fleet(snapshot())
        controllers.forEach { it.send(msg) }
    }

    private fun saveAssignments() {
        val file = assignmentsFile ?: return
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(EvsJson.encodeToString(assignmentsSerializer, assignments))
        tmp.renameTo(file)
    }
}
