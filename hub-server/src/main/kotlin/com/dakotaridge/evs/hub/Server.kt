package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import com.dakotaridge.evs.protocol.StandbyInfo
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import com.dakotaridge.evs.protocol.Target
import io.ktor.server.routing.post
import io.ktor.server.routing.delete
import io.ktor.server.routing.put
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.http.content.staticFiles
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.plugins.origin
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.time.LocalDateTime
import kotlin.time.Duration.Companion.seconds

/** How long after the hub starts before display and scene times are checked: screens reconnect first. */
internal const val SCHEDULE_START_DELAY_MS = 30_000L

fun Application.hubModule(
    fleet: Fleet,
    mediaDir: File,
    standby: StandbyStore = StandbyStore(File(mediaDir, ".standby")),
    guestPort: Int? = null,
    publicHost: String? = null,
    guests: GuestAccess = GuestAccess(),
    relay: Relay? = null,
    airplay: AirPlay? = null,
    admin: AdminContext? = null,
    hdmi: HdmiInputs? = null,
    library: VideoLibrary = VideoLibrary(File(mediaDir, "library")),
    programs: Programs = Programs(null, fleet, library),
    decks: Presentations = Presentations(File(mediaDir, "decks")),
    welcomes: Welcomes = Welcomes(null, fleet),
) {
    admin?.let { fleet.theme = loadTheme(it.settingsFile); fleet.tabletUpdates = loadTabletUpdates(it.settingsFile) }
    fleet.standby = standby.current
    // The tablets' video list and the TVs' copies follow the library; screens showing a
    // video or playlist that changed get it again.
    library.onChange = { programs.announce(); programs.refreshPlaying() }
    programs.announce()
    // Presentations: the tablets' list follows the uploads; slides are looked up by the fleet.
    fleet.decks = decks
    decks.onChange = { fleet.presentations = it }
    fleet.presentations = decks.infos()
    // Welcomes go up and come down on time.
    welcomes.announce()
    launch {
        while (true) {
            runCatching { welcomes.tick() }
            delay(5_000)
        }
    }
    guestPort?.let { guestPortGuard(it) }
    sameOriginGuard()
    // The screens show the guest page and code only when guests can reach the page.
    val shownHost = publicHost?.takeIf { guestPort != null }
    // AirPlay needs the relay too; whether the relay is up is checked as it goes.
    val airplayOn = airplay?.available == true && relay != null
    guests.onCodeChanged = { fleet.setGuestAccess(shownHost, it, airplayOn) }
    fleet.setGuestAccess(shownHost, guests.code, airplayOn)
    launch {
        while (true) {
            guests.tick()
            GuestUploads.cleanUp(File(mediaDir, "guest"))
            delay(60_000)
        }
    }
    // AirPlay receivers follow the zones open to guests and the code; a phone that starts
    // mirroring takes its zone's screens.
    if (airplayOn) {
        // Live: the stream is on the relay and a phone is still connected to the receiver.
        val shows = AirPlayShows(fleet, { spec ->
            relay!!.isLive(spec.path) && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { airplay!!.hasClient(spec) }
        })
        launch {
            while (true) {
                runCatching {
                    val wanted = airplay!!.specs(fleet.guestZones().map { (z, _) -> z.id to z.name }, guests.code)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { airplay.apply(wanted) }
                    shows.check(airplay.active())
                }.onFailure { this@hubModule.environment.log.warn("AirPlay: {}", it.message) }
                delay(2_000)
            }
        }
        monitor.subscribe(io.ktor.server.application.ApplicationStopped) { airplay!!.stopAll() }
    }
    // HDMI inputs: an input's pipeline runs while some screen shows it. Inputs sent from the
    // tablet as "hdmi 2" get the name set on the admin page.
    if (hdmi != null && relay != null && hdmi.available) {
        fleet.liveTitle = { path -> if (HdmiInputs.isInput(path)) hdmi.name(path) else null }
        launch {
            var cards = emptyList<HdmiInputs.Card>()
            val flat = HashMap<String, Int>()
            var scannedAt = 0L
            var tick = 0
            while (true) {
                runCatching {
                    val shown = fleet.snapshot().filter { it.online }
                        .mapNotNull { (it.playback.source as? com.dakotaridge.evs.protocol.MediaSource.LiveStream)?.path }
                        .filter(HdmiInputs::isInput).toSet()
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        if (System.currentTimeMillis() - scannedAt > 5_000) {
                            cards = hdmi.cards(); scannedAt = System.currentTimeMillis()
                            // The tablet's input picker: the cards plugged in now, by their names.
                            fleet.inputs = cards.map { com.dakotaridge.evs.protocol.InputInfo(it.id, hdmi.name(it.id), relay.playPort) }
                        }
                        hdmi.apply(shown, cards)
                    }
                    // No signal for 2 s in a row (one flat frame can be a real black slide
                    // changing): the screens show their slate; any detail brings the picture back.
                    for (id in shown) {
                        val s = hdmi.signal(id)
                        val flatFor = if (s == false) (flat[id] ?: 0) + 1 else 0
                        flat[id] = flatFor
                        fleet.liveSignal(id, flatFor < 2)
                    }
                    // The picture on the tablet's tiles and the admin page, for screens showing an
                    // input: from the hub's own copy (the boxes don't take one during live video).
                    if (++tick % 2 == 0) for (tv in fleet.snapshot()) {
                        if (!tv.online) continue
                        val id = (tv.playback.source as? com.dakotaridge.evs.protocol.MediaSource.LiveStream)?.path?.takeIf(HdmiInputs::isInput) ?: continue
                        hdmi.picture(id)?.let { fleet.thumbnail(tv.tvId, it) }
                    }
                }.onFailure { this@hubModule.environment.log.warn("HDMI inputs: {}", it.message) }
                delay(1_000)
            }
        }
        monitor.subscribe(io.ktor.server.application.ApplicationStopped) { hdmi.stopAll() }
    }
    // A guest who stops sharing their screen (or closes the tab) frees the screens.
    if (relay != null) launch {
        while (true) {
            delay(2_000)
            runCatching { relay.ended().forEach { fleet.stopShowing(it.source) } }
        }
    }
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        // The largest real message is a screen picture (~60 KB): a bigger frame is refused,
        // not read into memory.
        maxFrameSize = 4L * 1024 * 1024
    }
    install(PartialContent) // lets the TVs' players seek within media files
    launch {
        while (true) { delay(1_000); fleet.expireSilent() }
    }
    val scheduler = PowerScheduler()
    val sceneScheduler = SceneScheduler()
    launch {
        // After a hub restart, give the screens time to reconnect before anything fires: the
        // catch-up window still covers a time that passed meanwhile.
        delay(SCHEDULE_START_DELAY_MS)
        while (true) {
            val now = LocalDateTime.now()
            for (ev in scheduler.due(fleet.schedules, now)) {
                val n = fleet.setPower(ev.schedule.target, ev.on)
                if (n == null) {
                    // No screen there online yet (e.g. the hub just started): try again shortly.
                    scheduler.missed(ev)
                    continue
                }
                this@hubModule.environment.log.info("Schedule {}: displays {} ({} TVs)", ev.schedule.id, if (ev.on) "on" else "off", n)
            }
            // Scenes at their times (after the displays come on, at the same minute).
            for (s in sceneScheduler.due(programs.state.schedules, now)) {
                val name = programs.state.scenes.firstOrNull { it.id == s.sceneId }?.name ?: s.sceneId
                val error = programs.recall(s.sceneId)
                this@hubModule.environment.log.info("Scene schedule {}: {} {}", s.at, name, error ?: "recalled")
            }
            delay(15_000)
        }
    }
    // Screens offline, disk filling up, certificate expiring: email / web hook.
    admin?.alerts?.let { alerts ->
        launch(kotlinx.coroutines.Dispatchers.IO) {
            delay(60_000) // screens reconnect after a hub restart first
            while (true) {
                runCatching { alerts.tick(fleet) }.onFailure { this@hubModule.environment.log.warn("Alerts: {}", it.message) }
                delay(30_000)
            }
        }
    }

    routing {
        get("/health") { call.respondText("ok") }
        get("/") { call.respondText(guestPageHtml(publicHost, standby.current?.takeIf { it.kind == StandbyInfo.Kind.IMAGE }?.path, fleet.theme), ContentType.Text.Html) }
        // What a TV's screen shows (the tablet's tiles, the admin page). LAN only, like /api/fleet.
        get("/api/thumb/{id}") {
            val jpeg = fleet.thumbnail(call.parameters["id"] ?: "") ?: return@get call.respond(HttpStatusCode.NotFound)
            // Asked for with ?v=<thumbVersion>: a new picture has a new address.
            call.response.header(HttpHeaders.CacheControl, if (call.request.queryParameters["v"] != null) "private, max-age=3600" else "no-cache")
            call.respondBytes(jpeg, ContentType.Image.JPEG)
        }
        get("/api/fleet") {
            call.respondText(
                EvsJson.encodeToString(ListSerializer(TvStatus.serializer()), fleet.snapshot()),
                ContentType.Application.Json,
            )
        }
        staticFiles("/media", mediaDir)

        // Display power for scripts and testing: POST /api/power?on=false&zone=perimeter
        // (or &tv=<id>, or neither for all TVs).
        post("/api/power") {
            val q = call.request.queryParameters
            val on = q["on"]?.toBooleanStrictOrNull()
                ?: return@post call.respondText("on=true|false required", status = HttpStatusCode.BadRequest)
            val target = when {
                q["tv"] != null -> Target.Tv(q["tv"]!!)
                q["zone"] != null -> fleet.findZone(q["zone"]!!)?.let { Target.InZone(it.id) }
                    ?: return@post call.respondText("zone: ${fleet.zones.joinToString { it.id }}", status = HttpStatusCode.BadRequest)
                else -> Target.All
            }
            val n = fleet.setPower(target, on) ?: return@post call.respondText("no online TVs match", status = HttpStatusCode.NotFound)
            call.respondText("displays ${if (on) "on" else "off"}: $n TV(s)")
        }

        // The company standby screen: changed only on the admin page (behind its password),
        // served here at a versioned path for caching.
        get("/standby/{version}") {
            val info = standby.current?.takeIf { it.version == call.parameters["version"] }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable")
            // The type it was uploaded as, and no guessing: it is only ever shown as that.
            call.response.header("X-Content-Type-Options", "nosniff")
            val file = standby.fileFor(info)
            call.respond<io.ktor.server.http.content.LocalFileContent>(io.ktor.server.http.content.LocalFileContent(file, ContentType.parse(info.contentType)))
        }
        // Guest sharing, for scripts and before the tablet: the current code, a new code,
        // and which zones guests may share to (POST /api/zones/perimeter/guests?on=false).
        get("/api/guest") {
            call.respondText("code ${guests.code}${shownHost?.let { " at https://$it" } ?: " (guest page off: no certificate yet)"}\n" +
                fleet.zones.joinToString("") { "${it.id}: guests ${if (it.guestsAllowed) "on" else "off"}\n" })
        }
        post("/api/guest/rotate") { guests.rotate(); call.respondText("new code ${guests.code}") }
        post("/api/zones/{zone}/guests") {
            val on = call.request.queryParameters["on"]?.toBooleanStrictOrNull()
                ?: return@post call.respondText("on=true|false required", status = HttpStatusCode.BadRequest)
            if (!fleet.setZoneGuests(call.parameters["zone"]!!, on))
                return@post call.respondText("zone: ${fleet.zones.joinToString { it.id }}", status = HttpStatusCode.NotFound)
            call.respondText("guests ${if (on) "on" else "off"}")
        }
        guestRoutes(fleet, guests, mediaDir, relay, hdmi, library)
        admin?.let { adminRoutes(it, fleet, standby, guests, publicHost, guestPort != null, relay, airplay, hdmi, library, programs, decks) }
        webSocket("/ws") { handleSession(fleet, programs, welcomes) }
    }
}

private suspend fun DefaultWebSocketServerSession.handleSession(fleet: Fleet, programs: Programs, welcomes: Welcomes) {
    // Outgoing messages go through a channel so Fleet never blocks on a slow socket.
    val out = Channel<Message>(capacity = 256)
    val peer = Peer { out.trySend(it) }
    val writer = launch { for (m in out) send(Frame.Text(m.encode())) }

    var tvId: String? = null
    var isController = false
    try {
        for (frame in incoming) {
            if (frame !is Frame.Text) continue
            val msg = try {
                decodeMessage(frame.readText())
            } catch (e: Exception) {
                peer.send(Message.Error("Unreadable message: ${e.message}")); continue
            }
            when {
                msg is Message.ClockPing -> peer.send(Message.ClockPong(msg.clientSentMs, fleet.now()))
                msg is Message.TvConnect -> {
                    tvId = msg.hello.deviceId
                    fleet.tvConnected(msg.hello, peer, call.request.origin.remoteHost)
                }
                msg is Message.ControllerConnect -> {
                    isController = true
                    fleet.controllerConnected(peer)
                }
                msg is Message.StatusReport && tvId != null -> fleet.statusReport(tvId, msg.playback)
                msg is Message.Thumbnail && tvId != null ->
                    runCatching { java.util.Base64.getDecoder().decode(msg.jpegBase64) }.getOrNull()
                        ?.takeIf { it.size >= 3 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() } // a JPEG
                        ?.let { fleet.thumbnail(tvId!!, it) }
                // Scenes are the programs' business (they call the fleet, never the other way round).
                isController && msg is Message.RecallScene -> programs.recall(msg.id)?.let { peer.send(Message.Error(it)) }
                isController && msg is Message.SaveScene ->
                    runCatching { programs.saveCurrent(msg.name, msg.id) }.onFailure { peer.send(Message.Error(it.message ?: "Couldn't save the scene")) }
                isController && msg is Message.SaveWelcome ->
                    runCatching { welcomes.save(msg.welcome) }.onFailure { peer.send(Message.Error(it.message ?: "Couldn't save the welcome")) }
                isController && msg is Message.DeleteWelcome -> welcomes.delete(msg.id)
                isController -> fleet.handleControl(msg)?.let { peer.send(Message.Error(it)) }
                else -> peer.send(Message.Error("Say tv_connect or controller_connect first"))
            }
        }
    } finally {
        tvId?.let { fleet.tvDisconnected(it, peer) }
        if (isController) fleet.controllerDisconnected(peer)
        out.close()
        writer.cancel()
    }
}
