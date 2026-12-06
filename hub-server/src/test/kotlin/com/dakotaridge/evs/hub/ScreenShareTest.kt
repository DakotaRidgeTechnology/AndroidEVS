package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zones
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.setCookie
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Screen sharing through a stand-in for mediamtx (its WHIP and API endpoints). */
class ScreenShareTest {
    private val live = ConcurrentHashMap.newKeySet<String>()
    private val deleted = ConcurrentHashMap.newKeySet<String>()
    private val port = ServerSocket(0).use { it.localPort }
    private val fakeRelay: EmbeddedServer<*, *> = embeddedServer(Netty, port = port, host = "127.0.0.1") {
        routing {
            get("/v3/paths/list") { call.respondText("{\"items\":[" + live.joinToString(",") { "{\"name\":\"$it\",\"ready\":true}" } + "]}") }
            get("/v3/paths/get/{p}") {
                val p = call.parameters["p"]!!
                if (p in live) call.respondText("""{"name":"$p","ready": true}""") else call.respondText("{}", status = HttpStatusCode.NotFound)
            }
            post("/{p}/whip") {
                val offer = call.receiveText()
                call.response.header("Location", "/${call.parameters["p"]}/whip/session1")
                call.respondText("v=0\r\nanswer-for:${offer.length}", ContentType("application", "sdp"), HttpStatusCode.Created)
            }
            delete("/{p}/whip/session1") { deleted += call.parameters["p"]!!; call.respondText("") }
        }
    }.also { it.start() }

    @AfterTest fun stop() = fakeRelay.stop(0, 0)

    private class Tv : Peer {
        val got = mutableListOf<Message>()
        override fun send(message: Message) { got += message }
    }

    @Test
    fun guestScreenGoesToTheZoneAndEndsWhenTheyStop() = testApplication {
        val relay = Relay(api = "http://127.0.0.1:$port", whip = "http://127.0.0.1:$port", liveCacheMs = 0)
        val access = GuestAccess()
        val fleet = Fleet()
        val tvs = listOf("p1", "p2").associateWith { Tv() }
        tvs.forEach { (id, tv) -> fleet.tvConnected(TvHello(id, "onn", "1"), tv); fleet.handleControl(Message.AssignTv(id, id, Zones.PERIMETER)) }
        application { hubModule(fleet, Files.createTempDirectory("m").toFile(), guests = access, relay = relay) }

        val join = client.post("/guest/api/join") { setBody("""{"code":"${access.code}"}""") }
        val cookie = "$GUEST_COOKIE=" + join.setCookie().single().value
        assertTrue("\"screenShare\":true" in client.get("/guest/api/screens") { header(HttpHeaders.Cookie, cookie) }.bodyAsText())

        val r = client.post("/guest/api/screen?zone=perimeter") {
            header(HttpHeaders.Cookie, cookie); contentType(ContentType("application", "sdp")); setBody("v=0\r\noffer")
        }
        assertEquals(HttpStatusCode.Created, r.status, r.bodyAsText())
        assertTrue(r.bodyAsText().startsWith("v=0"))
        val location = r.headers[HttpHeaders.Location]!!
        val source = assertIs<MediaSource.LiveStream>(tvs.getValue("p1").got.filterIsInstance<Message.Play>().last().source)
        assertEquals(source, tvs.getValue("p2").got.filterIsInstance<Message.Play>().last().source)
        assertEquals("/guest/api/screen/${source.path}", location)

        // The TVs show it; the guest presses Stop: relay session ended, screens freed.
        tvs.keys.forEach { fleet.statusReport(it, PlaybackState(source, playing = true)) }
        assertEquals(HttpStatusCode.OK, client.delete(location) { header(HttpHeaders.Cookie, cookie) }.status)
        assertTrue(source.path in deleted)
        tvs.values.forEach { assertIs<Message.StopPlayback>(it.got.last()) }
    }

    @Test
    fun closedTabIsNoticedByTheRelayWatch() = runBlocking {
        val relay = Relay(api = "http://127.0.0.1:$port", whip = "http://127.0.0.1:$port", liveCacheMs = 0)
        relay.publish("guest-a", "v=0")
        live += "guest-a"
        assertTrue(relay.ended(now = 1_000).isEmpty())
        live -= "guest-a"
        assertTrue(relay.ended(now = 2_000).isEmpty())          // a short gap is allowed
        assertEquals("guest-a", relay.ended(now = 7_000).single().path)
    }

    @Test
    fun withoutCookieNoScreenShare() = testApplication {
        val relay = Relay(api = "http://127.0.0.1:$port", whip = "http://127.0.0.1:$port", liveCacheMs = 0)
        application { hubModule(Fleet(), Files.createTempDirectory("m").toFile(), relay = relay) }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/guest/api/screen?zone=perimeter") { setBody("v=0") }.status)
    }
}
