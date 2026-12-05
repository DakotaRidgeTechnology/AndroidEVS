package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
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

fun Application.hubModule(
    fleet: Fleet,
    mediaDir: File,
    standby: StandbyStore = StandbyStore(File(mediaDir, ".standby")),
    guestPort: Int? = null,
    publicHost: String? = null,
) {
    fleet.standby = standby.current
    guestPort?.let { guestPortGuard(it) }
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
    }
    install(PartialContent) // lets the TVs' players seek within media files
    launch {
        while (true) { delay(1_000); fleet.expireSilent() }
    }
    val scheduler = PowerScheduler()
    launch {
        while (true) {
            for (ev in scheduler.due(fleet.schedules, LocalDateTime.now())) {
                val n = fleet.setPower(ev.schedule.target, ev.on)
                this@hubModule.environment.log.info("Schedule {}: displays {} ({} TVs)", ev.schedule.id, if (ev.on) "on" else "off", n ?: 0)
            }
            delay(15_000)
        }
    }

    routing {
        get("/health") { call.respondText("ok") }
        get("/") { call.respondText(guestPageHtml(publicHost, standby.current?.path), ContentType.Text.Html) }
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

        // Company standby screen. Upload: PUT the raw file with its Content-Type, and the
        // original file name in X-File-Name. Served at a versioned path for caching.
        put("/api/standby") {
            val type = call.request.headers[HttpHeaders.ContentType] ?: ""
            val name = call.request.headers["X-File-Name"] ?: "standby"
            try {
                val info = standby.save(type, name, call.receiveChannel())
                fleet.standby = info
                call.respondText(EvsJson.encodeToString(StandbyInfo.serializer(), info), ContentType.Application.Json)
            } catch (e: StandbyStore.Rejected) {
                call.respondText(e.message ?: "rejected", status = HttpStatusCode.BadRequest)
            }
        }
        delete("/api/standby") {
            standby.clear()
            fleet.standby = null
            call.respond(HttpStatusCode.NoContent)
        }
        get("/standby/{version}") {
            val info = standby.current?.takeIf { it.version == call.parameters["version"] }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable")
            call.respondFile(standby.fileFor(info))
        }
        webSocket("/ws") { handleSession(fleet) }
    }
}

private suspend fun DefaultWebSocketServerSession.handleSession(fleet: Fleet) {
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
                    fleet.tvConnected(msg.hello, peer)
                }
                msg is Message.ControllerConnect -> {
                    isController = true
                    fleet.controllerConnected(peer)
                }
                msg is Message.StatusReport && tvId != null -> fleet.statusReport(tvId, msg.playback)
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
