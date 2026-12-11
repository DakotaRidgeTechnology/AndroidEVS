package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.PlaylistInfo
import com.dakotaridge.evs.protocol.Scene
import com.dakotaridge.evs.protocol.PowerSchedule
import kotlinx.serialization.builtins.ListSerializer
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.StreamingApps
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.ZoneInfo
import com.dakotaridge.evs.protocol.Zones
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

/** "Perimeter 2" before "Perimeter 10": numbers in names compare as numbers. */
internal val naturalOrder: Comparator<String> = Comparator { a, b ->
    val chunk = Regex("\\d+|\\D+")
    val x = chunk.findAll(a.lowercase()).map { it.value }.toList()
    val y = chunk.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(x.size, y.size)) {
        val (p, q) = x[i] to y[i]
        val c = if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)
        if (c != 0) return@Comparator c
    }
    x.size - y.size
}

/** Something the hub can send messages to: a connected TV or controller. */
fun interface Peer {
    fun send(message: Message)
}

/** What the hub remembers about a TV. Old files (name + zone only) still load. */
@Serializable
data class Assignment(val name: String, val zone: String?, val position: Int = 0)

/**
 * The hub's state: which TVs exist, what they are playing, and who is watching.
 * All methods are synchronized; the fleet is small and updates are rare.
 */
class Fleet(
    private val assignmentsFile: File? = null,
    private val schedulesFile: File? = assignmentsFile?.let { File(it.parentFile, "power-schedules.json") },
    private val zonesFile: File? = assignmentsFile?.let { File(it.parentFile, "zones.json") },
    private val clock: () -> Long = MonotonicClock::now,
    /** How far ahead a synced start is scheduled, so every TV can buffer first. */
    private val syncLeadMs: Long = 2_000,
    /** Local time, for display schedules (the hub's time zone). */
    private val localTime: () -> java.time.LocalDateTime = java.time.LocalDateTime::now,
) {
    private class TvEntry(var status: TvStatus, var peer: Peer?, var lastSeen: Long) {
        /** What this TV was last told about its name and zone. */
        var placementSent: Message.Placement? = null
        var guestInfoSent: Message.GuestInfo? = null
        var themeSent: Message.Theme? = null
        /** Network address it connected from, and its app version (admin page). */
        var address: String? = null
        var appVersion: String? = null
        /** The player is device owner, so it can restart the box when told. */
        var fullKiosk: Boolean = false
    }

    /** Live video sync target for the screens (EVS_LIVE_SYNC_MS), sent as they connect. */
    var liveSyncMs: Int = Message.LiveSync.DEFAULT_MS

    /** Colours for the TVs' notes and default standby screen, and the guest page. */
    var theme: Message.Theme = Message.Theme()
        @Synchronized set(value) { field = value; updateTvs(); controllers.forEach { it.send(value) } }

    /** A TV as the admin page sees it. */
    data class AdminTv(val status: TvStatus, val address: String?, val appVersion: String?, val fullKiosk: Boolean = false, val pictureAt: Long? = null)

    @Synchronized
    fun adminTvs(): List<AdminTv> = snapshot().map { s -> tvs[s.tvId]!!.let { AdminTv(s, it.address, it.appVersion, it.fullKiosk, thumbSeen[s.tvId]) } }

    /** Tell a connected full-kiosk player to restart its box. False if it can't be told. */
    @Synchronized
    fun rebootByPlayer(tvId: String): Boolean {
        val e = tvs[tvId] ?: return false
        val peer = e.peer?.takeIf { e.fullKiosk && e.status.online } ?: return false
        peer.send(Message.Reboot)
        return true
    }

    /** Guest page address and current code, shown on screens in zones guests may share to. */
    private var guestHost: String? = null
    private var guestCode: String? = null
    private var airplayOn = false

    /** [host]: the guest page (null: off); [airplay]: zones open to guests have AirPlay receivers. */
    @Synchronized
    fun setGuestAccess(host: String?, code: String?, airplay: Boolean = airplayOn) {
        guestHost = host; guestCode = code; airplayOn = airplay
        updateTvs()
    }

    private val tvs = LinkedHashMap<String, TvEntry>()

    /** The zones, in display order; edited from the tablet, persisted. */
    var zones: List<ZoneInfo> = zonesFile?.takeIf { it.exists() }?.let {
        runCatching { EvsJson.decodeFromString(ListSerializer(ZoneInfo.serializer()), it.readText()) }.getOrNull()
    } ?: Zones.defaults
        private set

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
    /** The video library and playlists: the tablets list them, the TVs keep copies of the videos. */
    var library = Message.Library(emptyList())
        private set

    @Synchronized
    fun setLibrary(videos: List<LibraryVideo>, playlists: List<PlaylistInfo>) {
        val msg = Message.Library(videos, playlists)
        if (msg == library) return
        library = msg
        controllers.forEach { it.send(msg) }
        tvs.values.forEach { it.peer?.send(msg) }
    }

    /** Saved scenes, for the tablets. */
    /** The hub's HDMI inputs; tablets are told when the list or a name changes. */
    var inputs: List<com.dakotaridge.evs.protocol.InputInfo> = emptyList()
        @Synchronized set(value) {
            if (value == field) return
            field = value
            controllers.forEach { it.send(Message.Inputs(value)) }
        }

    /** The presentations (admin page uploads), for the tablets; slides are looked up here. */
    var decks: Presentations? = null
    var presentations: List<com.dakotaridge.evs.protocol.Presentation> = emptyList()
        @Synchronized set(value) {
            if (value == field) return
            field = value
            controllers.forEach { it.send(Message.Presentations(value)) }
        }

    /** When tablets may update themselves (admin page, Apps & updates). */
    var tabletUpdates: Message.TabletUpdates = Message.TabletUpdates()
        @Synchronized set(value) { field = value; controllers.forEach { it.send(value) } }

    /** "Update tablets now": every connected tablet installs the hub's tablet app. Returns how many. */
    @Synchronized
    fun updateTablets(): Int { controllers.forEach { it.send(Message.UpdateTabletApp) }; return controllers.size }

    /** Welcomes on now or to come, for the tablets. */
    var welcomes: List<com.dakotaridge.evs.protocol.Welcome> = emptyList()
        @Synchronized set(value) {
            if (value == field) return
            field = value
            controllers.forEach { it.send(Message.Welcomes(value)) }
        }

    /** The welcome each screen should show now (none: not in the map). */
    private var welcomeShown: Map<String, Message.ShowWelcome> = emptyMap()

    /** Put up or take down welcomes: each screen is told only when its welcome changes. */
    @Synchronized
    fun showWelcomes(byTv: Map<String, Message.ShowWelcome>) {
        for (id in (welcomeShown.keys + byTv.keys)) {
            val now = byTv[id]
            if (now != welcomeShown[id]) tvs[id]?.peer?.send(now ?: Message.ShowWelcome(null))
        }
        welcomeShown = byTv
    }

    var scenes: List<Scene> = emptyList()
        @Synchronized set(value) {
            if (value == field) return
            field = value
            controllers.forEach { it.send(Message.Scenes(value)) }
        }
    private val controllers = LinkedHashSet<Peer>()
    private val assignments = HashMap<String, Assignment>()
    private val assignmentsSerializer = MapSerializer(String.serializer(), Assignment.serializer())

    init {
        assignmentsFile?.takeIf { it.exists() }?.let { file ->
            assignments += EvsJson.decodeFromString(assignmentsSerializer, file.readText())
            for ((id, a) in assignments) {
                tvs[id] = TvEntry(TvStatus(id, a.name, a.zone, online = false, position = a.position), null, 0)
            }
        }
    }

    fun now(): Long = clock()

    private val startedWallMs = System.currentTimeMillis()
    private val startedAt = clock()
    private val startedLocal = localTime()
    /** When each screen dropped off (local time), to catch up on schedules it missed meanwhile. */
    private val offlineSince = HashMap<String, java.time.LocalDateTime>()

    /** The schedules that cover [tvId] (in [zone]). */
    private fun schedulesFor(tvId: String, zone: String?) = schedules.filter {
        when (val t = it.target) {
            is Target.InZone -> t.zone == zone
            is Target.Tv -> t.tvId == tvId
            is Target.Tvs -> tvId in t.tvIds
            Target.All -> true
        }
    }

    /**
     * A screen coming back after a display schedule ran without it (offline, or the hub
     * not yet running) is put in the state that schedule left its zone in: on or off.
     * Only then: a display turned on by hand after hours stays on through a reconnect.
     */
    private fun catchUpSchedule(tvId: String, zone: String?, peer: Peer) {
        val since = offlineSince.remove(tvId) ?: startedLocal
        val (at, on) = PowerScheduler.lastTransition(schedulesFor(tvId, zone), localTime()) ?: return
        if (at.isAfter(since)) peer.send(Message.Power(on))
    }

    /**
     * Each screen for the health watch: its status and when it was last heard from (wall
     * clock; a screen not seen since the hub started counts from the start).
     */
    @Synchronized
    fun healthScreens(wallNowMs: Long = System.currentTimeMillis()): List<Pair<TvStatus, Long>> = snapshot().map { s ->
        val e = tvs[s.tvId]!!
        s to if (e.lastSeen <= 0L || e.lastSeen < startedAt) startedWallMs else wallNowMs - (now() - e.lastSeen)
    }

    /** The latest picture of each TV's screen: version (changes with the picture) and JPEG. */
    private val thumbs = HashMap<String, Pair<Long, ByteArray>>()
    /**
     * Picture versions go in the pictures' addresses, which browsers and the tablet keep for an
     * hour: they start from the clock, so a restarted hub never hands out an address an old
     * picture already had.
     */
    private var thumbCounter = System.currentTimeMillis()
    /** When each TV last sent a picture, changed or not (wall clock): a stale one shows on the admin page. */
    private val thumbSeen = HashMap<String, Long>()

    /** A TV's picture of its own screen. Same picture again: nothing to tell anyone. */
    @Synchronized
    fun thumbnail(tvId: String, jpeg: ByteArray) {
        if (tvId !in tvs || jpeg.size > MAX_THUMB_BYTES) return
        thumbSeen[tvId] = System.currentTimeMillis()
        if (thumbs[tvId]?.second?.contentEquals(jpeg) == true) return
        thumbs[tvId] = ++thumbCounter to jpeg
        broadcastFleet()
    }

    @Synchronized
    fun thumbnail(tvId: String): ByteArray? = thumbs[tvId]?.second

    @Synchronized
    fun snapshot(): List<TvStatus> {
        val zoneOrder = zones.withIndex().associate { (i, z) -> z.id to i }
        return tvs.values.map { e -> e.status.copy(thumbVersion = thumbs[e.status.tvId]?.first ?: 0) }
            .sortedWith(compareBy<TvStatus>({ zoneOrder[it.zone] ?: Int.MAX_VALUE }, { it.position }).then(compareBy(naturalOrder) { it.name }))
    }

    @Synchronized
    fun tvConnected(hello: TvHello, peer: Peer, address: String? = null) {
        var a = assignments[hello.deviceId]
        val suggested = hello.suggestedName?.trim()?.ifEmpty { null }
        if (a == null && suggested != null) {
            // Name and zone given when the box was provisioned: a new display sets itself up,
            // creating its zone if there isn't one by that name yet.
            val zone = hello.suggestedZone?.trim()?.ifEmpty { null }?.let { findZone(it) ?: addZone(it) }?.id
            a = Assignment(suggested, zone, endOf(zone))
            assignments[hello.deviceId] = a
            saveAssignments()
        }
        val prev = tvs[hello.deviceId]?.status
        val status = TvStatus(
            tvId = hello.deviceId,
            name = a?.name ?: prev?.name ?: newName(hello.deviceId),
            zone = a?.zone,
            online = true,
            model = hello.model,
            apps = hello.apps.filter { StreamingApps.known(it) },
            position = a?.position ?: Int.MAX_VALUE,
        )
        tvs[hello.deviceId] = TvEntry(status, peer, now()).also { it.address = address; it.appVersion = hello.appVersion; it.fullKiosk = hello.fullKiosk }
        peer.send(Message.Standby(standby))
        if (library.videos.isNotEmpty()) peer.send(library)
        // Screens start at the default: only a different setting needs saying.
        if (liveSyncMs != Message.LiveSync.DEFAULT_MS) peer.send(Message.LiveSync(liveSyncMs))
        welcomeShown[hello.deviceId]?.let { peer.send(it) }
        catchUpSchedule(hello.deviceId, status.zone, peer)
        broadcastFleet()
    }

    @Synchronized
    fun tvDisconnected(tvId: String, peer: Peer) {
        val entry = tvs[tvId] ?: return
        if (entry.peer !== peer) return // a newer connection already replaced this one
        entry.peer = null
        entry.status = entry.status.copy(online = false)
        offlineSince.putIfAbsent(tvId, localTime())
        broadcastFleet()
    }

    @Synchronized
    fun statusReport(tvId: String, playback: PlaybackState) {
        val entry = tvs[tvId] ?: return
        entry.lastSeen = now()
        val before = entry.status
        entry.status = before.copy(playback = playback, online = entry.peer != null)
        // Back after going quiet on the same connection: catch up as on a reconnect.
        if (!before.online && entry.peer != null && tvId in offlineSince) catchUpSchedule(tvId, before.zone, entry.peer!!)
        // Live video other than an HDMI input (AirPlay, a shared screen): the box sends no
        // picture then and the hub has none of its own, so drop the old one rather than show it.
        val live = (playback.source as? MediaSource.LiveStream)?.path
        val dropped = live != null && !HdmiInputs.isInput(live) && thumbs.remove(tvId) != null
        // Each TV reports every second. Tell the tablets only what they'd see change, not the
        // position ticking on (they don't show it) or the live stats (the admin page polls those).
        fun PlaybackState.shown() = copy(positionMs = 0, atHubMs = 0, liveStats = null)
        if (!dropped && before.online == entry.status.online && before.playback.shown() == playback.shown()) return
        broadcastFleet()
    }

    /** The name of a live input (e.g. "hdmi-2" -> "Front desk PC"), for what the tablet sends. */
    var liveTitle: (String) -> String? = { null }

    /** Stop the TVs that are showing the live stream at [path]. Returns how many. */
    @Synchronized
    fun stopLive(path: String): Int {
        val ids = tvs.values.filter { it.peer != null && (it.status.playback.source as? MediaSource.LiveStream)?.path == path }.map { it.status.tvId }
        ids.forEach { tvs[it]!!.peer!!.send(Message.StopPlayback) }
        return ids.size
    }

    /** Tell the TVs showing the live stream at [path] whether it has a picture. */
    @Synchronized
    fun liveSignal(path: String, signal: Boolean) {
        tvs.values.filter { it.peer != null && (it.status.playback.source as? MediaSource.LiveStream)?.path == path }
            .forEach { it.peer!!.send(Message.LiveSignal(path, signal)) }
    }

    /** Stop the TVs that are showing [source]. Returns how many. */
    @Synchronized
    fun stopShowing(source: MediaSource): Int {
        val ids = tvs.values.filter { it.peer != null && it.status.playback.source == source }.map { it.status.tvId }
        ids.forEach { tvs[it]!!.peer!!.send(Message.StopPlayback) }
        return ids.size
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
                offlineSince.putIfAbsent(e.status.tvId, localTime())
            }
        }
        if (changed) broadcastFleet()
    }

    @Synchronized
    fun controllerConnected(peer: Peer) {
        controllers += peer
        peer.send(Message.Zones(zones))
        peer.send(Message.Fleet(snapshot()))
        peer.send(Message.Standby(standby))
        peer.send(Message.Schedules(schedules))
        peer.send(library)
        peer.send(Message.Scenes(scenes))
        if (inputs.isNotEmpty()) peer.send(Message.Inputs(inputs))
        if (presentations.isNotEmpty()) peer.send(Message.Presentations(presentations))
        if (welcomes.isNotEmpty()) peer.send(Message.Welcomes(welcomes))
        peer.send(tabletUpdates)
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
                val source = when (val src = msg.source) {
                    is MediaSource.LiveStream -> liveTitle(src.path)?.let { src.copy(title = it) } ?: src
                    // The tablet says which presentation and page; the hub says where the picture is.
                    is MediaSource.Slide -> decks?.get(src.deckId)?.takeIf { it.files.isNotEmpty() }?.slide(src.page)
                        ?: return "That presentation is gone"
                    else -> src
                }
                ids.forEach { tvs[it]!!.peer!!.send(Message.Play(source, startAt, 0, msg.loop)) }
            }
            is Message.MoveContent -> {
                val from = tvs[msg.fromTvId]?.status ?: return "Unknown TV ${msg.fromTvId}"
                val source = from.playback.source ?: return "${from.name} is not playing anything"
                val ids = online(resolve(msg.to).filter { it != msg.fromTvId }) ?: return "No online TVs match that target"
                val startAt = now() + syncLeadMs
                val position = from.playback.positionAt(startAt)
                ids.forEach { tvs[it]!!.peer!!.send(Message.Play(source, startAt, position, loop = source is MediaSource.Playlist)) }
                if (msg.stopSource) tvs[msg.fromTvId]?.peer?.send(Message.StopPlayback)
            }
            is Message.Stop -> {
                online(resolve(msg.target))?.forEach { tvs[it]!!.peer!!.send(Message.StopPlayback) }
            }
            is Message.SetPower -> setPower(msg.target, msg.on) ?: return "No online TVs match that target"
            is Message.SetVolume -> {
                val ids = online(resolve(msg.target)) ?: return "No online TVs match that target"
                ids.forEach { tvs[it]!!.peer!!.send(Message.Volume(msg.change, msg.steps.coerceIn(1, 20))) }
            }
            is Message.OpenApp -> {
                val app = msg.app
                if (app != null && !StreamingApps.known(app)) return "Unknown app $app"
                val ids = online(resolve(msg.target)) ?: return "No online TVs match that target"
                val able = if (app == null) ids else ids.filter { app in tvs[it]!!.status.apps }
                if (able.isEmpty()) return "${StreamingApps.name(app!!)} isn't on ${if (ids.size == 1) "that screen" else "those screens"} yet: see the README (Streaming apps)"
                able.forEach { tvs[it]!!.peer!!.send(Message.LaunchApp(app)) }
            }
            is Message.SetSchedules -> {
                val bad = msg.schedules.firstOrNull { PowerScheduler.parse(it.onAt) == null || PowerScheduler.parse(it.offAt) == null }
                if (bad != null) return "Times must be HH:mm (got ${bad.onAt} / ${bad.offAt})"
                setSchedules(msg.schedules)
            }
            is Message.AssignTv -> {
                val entry = tvs[msg.tvId] ?: return "Unknown TV ${msg.tvId}"
                val name = msg.name.trim().ifEmpty { return "A TV needs a name" }
                if (msg.zone != null && zones.none { it.id == msg.zone }) return "Unknown zone ${msg.zone}"
                val position = if (entry.status.zone == msg.zone) entry.status.position else endOf(msg.zone)
                place(msg.tvId, Assignment(name, msg.zone, position))
                saveAssignments()
                broadcastFleet()
            }
            is Message.SaveZones -> {
                val z = msg.zones.map { it.copy(id = it.id.trim(), name = it.name.trim()) }
                if (z.any { it.id.isEmpty() || it.name.isEmpty() }) return "Every zone needs a name"
                if (z.map { it.id }.toSet().size != z.size) return "Two zones have the same id"
                if (z.map { it.name.lowercase() }.toSet().size != z.size) return "Two zones have the same name"
                val gone = zones.map { it.id }.toSet() - z.map { it.id }.toSet()
                zones = z
                zonesFile?.let { writeAtomically(it, EvsJson.encodeToString(ListSerializer(ZoneInfo.serializer()), z)) }
                // TVs in a deleted zone become unassigned, after any already unassigned.
                tvs.values.filter { it.status.zone in gone }.sortedBy { it.status.position }.forEach {
                    place(it.status.tvId, Assignment(it.status.name, null, endOf(null)))
                }
                saveAssignments()
                if (gone.isNotEmpty()) setSchedules(schedules.filterNot { (it.target as? Target.InZone)?.zone in gone })
                controllers.forEach { it.send(Message.Zones(zones)) }
                broadcastFleet()
            }
            is Message.ArrangeZone -> {
                if (msg.zone != null && zones.none { it.id == msg.zone }) return "Unknown zone ${msg.zone}"
                msg.tvIds.firstOrNull { it !in tvs }?.let { return "Unknown TV $it" }
                if (msg.tvIds.toSet().size != msg.tvIds.size) return "A TV is listed twice"
                msg.tvIds.forEachIndexed { i, id -> place(id, Assignment(tvs[id]!!.status.name, msg.zone, i)) }
                saveAssignments()
                broadcastFleet()
            }
            is Message.ForgetTv -> {
                val entry = tvs[msg.tvId] ?: return "Unknown TV ${msg.tvId}"
                assignments -= msg.tvId
                if (entry.peer == null) { tvs -= msg.tvId; thumbs -= msg.tvId; thumbSeen -= msg.tvId }
                else entry.status = entry.status.copy(name = newName(msg.tvId), zone = null, position = Int.MAX_VALUE)
                saveAssignments()
                broadcastFleet()
            }
            is Message.Identify -> {
                val entry = tvs[msg.tvId] ?: return "Unknown TV ${msg.tvId}"
                val peer = entry.peer ?: return "${entry.status.name} is offline"
                peer.send(Message.ShowIdentity(entry.status.name, entry.status.zone?.let { findZone(it)?.name }))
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

    /** A zone by id or (case-insensitive) name. */
    @Synchronized
    /** A new zone at the end, named as given ("break_room" becomes "Break room"). */
    private fun addZone(given: String): ZoneInfo {
        val name = if (' ' !in given && '_' in given) given.replace('_', ' ').replaceFirstChar { it.uppercase() } else given
        val zone = ZoneInfo(Zones.newId(name, zones.map { it.id }), name)
        zones = zones + zone
        zonesFile?.let { writeAtomically(it, EvsJson.encodeToString(ListSerializer(ZoneInfo.serializer()), zones)) }
        controllers.forEach { it.send(Message.Zones(zones)) }
        return zone
    }

    fun findZone(idOrName: String): ZoneInfo? =
        zones.firstOrNull { it.id == idOrName } ?: zones.firstOrNull { it.name.equals(idOrName.trim(), ignoreCase = true) }

    private fun newName(tvId: String) = "New TV ${tvId.takeLast(4)}"

    /** The position after the last TV in [zone]. */
    private fun endOf(zone: String?): Int =
        (tvs.values.filter { it.status.zone == zone && it.status.position != Int.MAX_VALUE }.maxOfOrNull { it.status.position } ?: -1) + 1

    private fun place(tvId: String, a: Assignment) {
        assignments[tvId] = a
        tvs[tvId]?.let { it.status = it.status.copy(name = a.name, zone = a.zone, position = a.position) }
    }

    private fun setSchedules(list: List<PowerSchedule>) {
        schedules = list
        schedulesFile?.let { writeAtomically(it, EvsJson.encodeToString(ListSerializer(PowerSchedule.serializer()), list)) }
        controllers.forEach { it.send(Message.Schedules(list)) }
    }

    private fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }

    private fun online(ids: List<String>): List<String>? =
        ids.filter { tvs[it]?.peer != null }.ifEmpty { null }

    private fun PlaybackState.positionAt(hubMs: Long): Long =
        if (playing) positionMs + (hubMs - atHubMs).coerceAtLeast(0) else positionMs

    private fun broadcastFleet() {
        val msg = Message.Fleet(snapshot())
        controllers.forEach { it.send(msg) }
        updateTvs()
    }

    /** Tell each TV what it shows about itself (name, zone, guest code), when that changed. */
    private fun updateTvs() {
        tvs.values.forEach { e ->
            val peer = e.peer ?: return@forEach
            val zone = e.status.zone?.let { findZone(it) }
            val p = Message.Placement(e.status.name, zone?.name)
            if (p != e.placementSent) { peer.send(p); e.placementSent = p }
            val open = zone?.guestsAllowed == true && (guestHost != null || airplayOn)
            val g = Message.GuestInfo(guestHost, guestCode?.takeIf { open }, zone?.name?.takeIf { open && airplayOn })
            if (g != e.guestInfoSent) { peer.send(g); e.guestInfoSent = g }
            if (theme != e.themeSent) { peer.send(theme); e.themeSent = theme }
        }
    }

    // ---- guest sharing (the guest page on the HTTPS port) ----

    /** The zones guests may share to, each with its TVs. */
    @Synchronized
    fun guestZones(): List<Pair<ZoneInfo, List<TvStatus>>> {
        val all = snapshot()
        return zones.filter { it.guestsAllowed }.map { z -> z to all.filter { it.zone == z.id } }
    }

    /**
     * Resolve a guest's choice: a whole zone, or one TV in it. Null when the zone doesn't
     * take guests or the TV isn't in such a zone.
     */
    @Synchronized
    fun guestTarget(zone: String?, tvId: String?): Target? {
        if (tvId != null) {
            val tv = tvs[tvId]?.status ?: return null
            return if (tv.zone?.let { findZone(it) }?.guestsAllowed == true) Target.Tv(tvId) else null
        }
        val z = zone?.let { findZone(it) }?.takeIf { it.guestsAllowed } ?: return null
        return Target.InZone(z.id)
    }

    /** Turn guest sharing on or off for a zone. Returns false for an unknown zone. */
    @Synchronized
    fun setZoneGuests(zoneId: String, on: Boolean): Boolean {
        val z = findZone(zoneId) ?: return false
        return handleControl(Message.SaveZones(zones.map { if (it.id == z.id) it.copy(guests = on) else it })) == null
    }

    private fun saveAssignments() {
        writeAtomically(assignmentsFile ?: return, EvsJson.encodeToString(assignmentsSerializer, assignments))
    }
}

/** A screen picture is a small JPEG (about 20 KB); anything much bigger is refused. */
const val MAX_THUMB_BYTES = 256 * 1024
