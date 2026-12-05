package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.HubConnection
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zones
import com.dakotaridge.evs.protocol.fleetView
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real hub on a real port; 9 TVs and a tablet using the same client code the apps ship. */
class ResilienceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = HttpClient(CIO) { install(WebSockets) }
    private val port = ServerSocket(0).use { it.localPort }
    private val dataDir = Files.createTempDirectory("evs-data").toFile()
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    private fun startHub() {
        val fleet = Fleet(File(dataDir, "assign.json"))
        server = embeddedServer(Netty, port = port, host = "127.0.0.1") { hubModule(fleet, dataDir) }.start(wait = false)
    }
    private fun stopHub() { server?.stop(100, 500); server = null }

    private inner class FakeTv(val id: String) {
        val plays = CopyOnWriteArrayList<Message.Play>()
        @Volatile var reporting = true
        val conn = HubConnection(http, { "ws://127.0.0.1:$port/ws" }, { Message.TvConnect(TvHello(id, "sim", "1")) }, scope)
        init {
            conn.start()
            scope.launch { conn.incoming.filterIsInstance<Message.Play>().collect { plays += it } }
            scope.launch { while (isActive) { if (reporting) conn.send(Message.StatusReport(PlaybackState())); delay(500) } }
        }
    }

    private inner class FakeTablet {
        val conn = HubConnection(http, { "ws://127.0.0.1:$port/ws" }, { Message.ControllerConnect("tablet") }, scope)
        private val view = conn.fleetView(scope) // the tablet app's own logic
        val fleet: List<TvStatus> get() = view.value
        init { conn.start() }
    }

    private suspend fun eventually(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        try { withTimeout(timeoutMs) { while (!cond()) delay(50) } } catch (e: Exception) { throw AssertionError("timed out waiting for: $what", e) }
    }

    @AfterTest fun tearDown() { scope.cancel(); stopHub(); http.close() }

    @Test
    fun fullOfficeSurvivesHubRestartAndDeadTv() = runBlocking {
        startHub()
        val tvs = (1..9).map { FakeTv("tv$it") }
        val tablet = FakeTablet()
        eventually("9 TVs online") { tablet.fleet.count { it.online } == 9 }
        (1..7).forEach { tablet.conn.send(Message.AssignTv("tv$it", "Perimeter $it", Zones.PERIMETER)) }
        tablet.conn.send(Message.AssignTv("tv8", "Front desk", Zones.FRONT_DESK))
        tablet.conn.send(Message.AssignTv("tv9", "Conference room", Zones.CONFERENCE_ROOM))
        eventually("zones assigned") { tablet.fleet.count { it.zone == Zones.PERIMETER } == 7 }

        // Clock sync over the real socket: on one machine every TV should agree within a few ms.
        eventually("clocks synced") { tvs.all { it.conn.clock.isReady } }
        val offsets = tvs.map { it.conn.clock.offsetMs }
        assertTrue(offsets.max() - offsets.min() <= 5, "clock offsets $offsets")

        // One synced send reaches exactly the 7 perimeter TVs with the same start instant.
        tablet.conn.send(Message.SendContent(Target.InZone(Zones.PERIMETER), MediaSource.HubFile("reel.mp4"), loop = true))
        eventually("perimeter got Play") { tvs.take(7).all { it.plays.size == 1 } }
        assertEquals(1, tvs.take(7).map { it.plays.single().startAtHubMs }.distinct().size)
        assertTrue(tvs.drop(7).all { it.plays.isEmpty() })

        // Hub restarts (power cut, update): everyone reconnects and zones survive.
        stopHub()
        eventually("tablet sees hub down") { !tablet.conn.connected.value }
        assertTrue(tablet.fleet.none { it.online }, "tablet must not show TVs online while the hub is down")
        assertFalse(tablet.conn.send(Message.Stop(Target.All)), "commands must not queue while offline")
        delay(1_500)
        startHub()
        val restartedAt = System.currentTimeMillis()
        eventually("all 9 back after restart") { tablet.fleet.count { it.online } == 9 }
        println("all 9 TVs back ${System.currentTimeMillis() - restartedAt} ms after hub restart")
        assertEquals(7, tablet.fleet.count { it.zone == Zones.PERIMETER })
        assertTrue(tvs.take(7).all { it.plays.size == 1 } && tvs.drop(7).all { it.plays.isEmpty() },
            "a queued command leaked through the restart")

        // A TV that hangs (socket open, no reports) shows offline within seconds.
        tvs[7].reporting = false
        val hungAt = System.currentTimeMillis()
        eventually("hung TV shown offline", 10_000) { tablet.fleet.single { it.tvId == "tv8" }.online.not() }
        println("hung TV shown offline after ${System.currentTimeMillis() - hungAt} ms")
        tvs[7].reporting = true
        eventually("recovered TV back online", 5_000) { tablet.fleet.single { it.tvId == "tv8" }.online }
    }
}
