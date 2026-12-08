package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.TvHello
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecurityTest {
    @Test
    fun otherSitesCantDriveTheHub() = testApplication {
        val fleet = Fleet()
        application { hubModule(fleet, Files.createTempDirectory("origin").toFile()) }
        // A page on another site: refused, for the API and the control WebSocket.
        val r = client.post("/api/guest/rotate") { header(HttpHeaders.Origin, "https://evil.example") }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        val ws = createClient { install(WebSockets) }
        assertFailsWith<Exception> {
            ws.webSocket("/ws", request = { header(HttpHeaders.Origin, "http://evil.example") }) { incoming.receive() }
        }
        // The hub's own pages (same origin), and apps and scripts (no Origin): allowed.
        assertEquals(HttpStatusCode.OK, client.post("/api/guest/rotate") { header(HttpHeaders.Origin, "http://hub.lan:8080"); header(HttpHeaders.Host, "hub.lan:8080") }.status)
        assertEquals(HttpStatusCode.OK, client.post("/api/guest/rotate").status)
    }

    @Test
    fun sameOriginComparesTheSite() {
        assertTrue(sameOrigin("http://10.0.1.172:8080", "10.0.1.172:8080"))
        assertTrue(sameOrigin("https://connect.example.com", "connect.example.com"))
        assertTrue(sameOrigin("https://connect.example.com", "connect.example.com:443"))
        assertFalse(sameOrigin("http://10.0.1.172:9000", "10.0.1.172:8080"))
        assertFalse(sameOrigin("null", "10.0.1.172:8080"))
        assertFalse(sameOrigin("https://evil.example", "connect.example.com"))
    }

    @Test
    fun guestLinksMustBeOnTheInternet() {
        val public = { _: String -> listOf(InetAddress.getByName("93.184.216.34")) }
        val lan = { _: String -> listOf(InetAddress.getByName("10.0.1.172")) }
        assertTrue(GuestLinks.fromInternet("https://example.com/page", public))
        assertFalse(GuestLinks.fromInternet("http://example.com/page", public))
        assertFalse(GuestLinks.fromInternet("https://192.168.1.1/", public))
        assertFalse(GuestLinks.fromInternet("https://10.0.1.172:8080/", public))
        assertFalse(GuestLinks.fromInternet("https://[::1]/", public))
        assertFalse(GuestLinks.fromInternet("https://printer.local/", public))
        assertFalse(GuestLinks.fromInternet("https://connect.example.com/", lan), "a name pointing into the office")
        assertFalse(GuestLinks.fromInternet("https://user@example.com/", public))
    }

    @Test
    fun oneDeviceCantLockTheAdminOut() {
        val a = AdminAuth(Files.createTempDirectory("auth").toFile())
        a.setPassword("correct horse", a.setupCode())
        repeat(12) { a.login("wrong", "10.0.0.9") }
        assertTrue(a.login("correct horse", "10.0.0.9") is AdminAuth.Result.Refused)
        assertTrue(a.login("correct horse", "10.0.0.5") is AdminAuth.Result.Ok)
    }

    @Test
    fun theTabletsHearOnlyWhatTheyWouldSeeChange() {
        val fleet = Fleet()
        val tv = Peer { }
        fleet.tvConnected(TvHello("tv1", "sim", "1"), tv)
        val got = mutableListOf<Message>()
        fleet.controllerConnected(Peer { got += it })
        got.clear()
        val video = MediaSource.HubFile("reel.mp4")
        fleet.statusReport("tv1", PlaybackState(video, playing = true, positionMs = 1_000, atHubMs = 1))
        assertEquals(1, got.count { it is Message.Fleet })
        fleet.statusReport("tv1", PlaybackState(video, playing = true, positionMs = 2_000, atHubMs = 2))
        assertEquals(1, got.count { it is Message.Fleet }, "only the position moved")
        fleet.statusReport("tv1", PlaybackState(video, playing = false, positionMs = 2_000, atHubMs = 3))
        assertEquals(2, got.count { it is Message.Fleet })
    }

    @Test
    fun anAirPlayScreenDropsItsOldPicture() {
        val fleet = Fleet()
        fleet.tvConnected(TvHello("tv1", "sim", "1"), Peer { })
        fleet.thumbnail("tv1", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1))
        fleet.statusReport("tv1", PlaybackState(MediaSource.LiveStream("airplay-perimeter"), playing = true))
        assertEquals(null, fleet.thumbnail("tv1"))
        assertEquals(0, fleet.snapshot().single().thumbVersion)
    }
}
