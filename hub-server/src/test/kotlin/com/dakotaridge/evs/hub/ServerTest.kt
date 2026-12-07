package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zones
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ServerTest {
    private suspend fun DefaultClientWebSocketSession.say(m: Message) = send(Frame.Text(m.encode()))
    private suspend fun DefaultClientWebSocketSession.next(): Message {
        // A TV is told its name whenever it (or the fleet) changes; these tests don't look at that.
        while (true) {
            val m = decodeMessage((incoming.receive() as Frame.Text).readText())
            if (m !is Message.Placement && m !is Message.GuestInfo && m !is Message.Theme) return m
        }
    }

    @Test
    fun tabletSendsToPerimeterAndTvReceivesPlay() = testApplication {
        val media = Files.createTempDirectory("media").toFile()
        media.resolve("reel.mp4").writeBytes(ByteArray(1000) { it.toByte() })
        val fleet = Fleet()
        application { hubModule(fleet, media) }
        val client = createClient { install(WebSockets) }

        coroutineScope {
        val tvGotPlay = CompletableDeferred<Message.Play>()
        val tvReady = CompletableDeferred<Unit>()
        val tvJob = launch {
            client.webSocket("/ws") {
                say(Message.TvConnect(TvHello("tv1", "onn 4K Pro", "1")))
                assertIs<Message.Standby>(next()) // current standby screen, sent on connect
                say(Message.ClockPing(42))
                assertIs<Message.ClockPong>(next()).also { assertEquals(42, it.clientSentMs) }
                tvReady.complete(Unit)
                tvGotPlay.complete(assertIs<Message.Play>(next()))
            }
        }
        withTimeout(10_000) { tvReady.await() }

        client.webSocket("/ws") {
            say(Message.ControllerConnect("tablet"))
            assertIs<Message.Zones>(next())
            assertEquals(1, assertIs<Message.Fleet>(next()).tvs.size)
            assertIs<Message.Standby>(next())
            assertIs<Message.Schedules>(next())
            assertIs<Message.Library>(next())
            assertIs<Message.Scenes>(next())
            assertIs<Message.TabletUpdates>(next())
            say(Message.AssignTv("tv1", "Perimeter 1", Zones.PERIMETER))
            assertEquals(Zones.PERIMETER, assertIs<Message.Fleet>(next()).tvs.single().zone)
            say(Message.SendContent(Target.InZone(Zones.PERIMETER), MediaSource.HubFile("reel.mp4")))
        }

        val play = withTimeout(10_000) { tvGotPlay.await() }
        assertEquals(MediaSource.HubFile("reel.mp4"), play.source)
        assertTrue(play.startAtHubMs > System.currentTimeMillis())
        tvJob.join()
        }

        // Media is served with range support so players can seek.
        val ranged = client.get("/media/reel.mp4") { header("Range", "bytes=10-19") }
        assertEquals(HttpStatusCode.PartialContent, ranged.status)
        assertTrue("\"tvId\":\"tv1\"" in client.get("/api/fleet").bodyAsText())
    }

    @Test
    fun powerApiTurnsZoneDisplaysOff() = testApplication {
        val fleet = Fleet()
        application { hubModule(fleet, Files.createTempDirectory("media").toFile()) }
        val client = createClient { install(WebSockets) }
        assertEquals(HttpStatusCode.BadRequest, client.post("/api/power?zone=perimeter").status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/power?on=false&zone=perimeter").status, "no TVs yet")

        client.webSocket("/ws") {
            say(Message.TvConnect(TvHello("tv1", "sim", "1")))
            assertIs<Message.Standby>(next())
            fleet.handleControl(Message.AssignTv("tv1", "Perimeter 1", Zones.PERIMETER))
            assertEquals(HttpStatusCode.BadRequest, client.post("/api/power?on=false&zone=lobby").status)
            val r = client.post("/api/power?on=false&zone=perimeter")
            assertEquals("displays off: 1 TV(s)", r.bodyAsText())
            assertEquals(Message.Power(false), next())
            client.post("/api/power?on=true")
            assertEquals(Message.Power(true), next())
        }
    }
}
