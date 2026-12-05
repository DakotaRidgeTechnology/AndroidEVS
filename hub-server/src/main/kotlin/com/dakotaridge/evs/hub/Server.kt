package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.EvsJson
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.http.ContentType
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
import kotlin.time.Duration.Companion.seconds

fun Application.hubModule(fleet: Fleet, mediaDir: File) {
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
    }
    install(PartialContent) // lets the TVs' players seek within media files
    launch {
        while (true) { delay(1_000); fleet.expireSilent() }
    }

    routing {
        get("/health") { call.respondText("ok") }
        get("/api/fleet") {
            call.respondText(
                EvsJson.encodeToString(ListSerializer(TvStatus.serializer()), fleet.snapshot()),
                ContentType.Application.Json,
            )
        }
        staticFiles("/media", mediaDir)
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
