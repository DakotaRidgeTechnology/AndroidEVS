package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.StandbyInfo
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.setCookie
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StandbyTest {
    /** The admin page's context, and signing in: the standby screen is changed there only. */
    private val adminDir = Files.createTempDirectory("admin").toFile()
    private val admin = AdminContext(
        auth = AdminAuth(File(adminDir, "data")),
        apps = Apps(File(adminDir, "apps"), File(adminDir, "data/github-token")),
        provisioner = Provisioner(File(adminDir, "none.sh"), File(adminDir, "reports")),
        settingsFile = File(adminDir, "data/settings.json"),
    )

    private suspend fun ApplicationTestBuilder.signIn(): String {
        val r = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return "$ADMIN_COOKIE=" + r.setCookie().single { it.name == ADMIN_COOKIE }.value
    }

    private suspend fun DefaultClientWebSocketSession.next(): Message {
        // A TV is told its name whenever it (or the fleet) changes; these tests don't look at that.
        while (true) {
            val m = decodeMessage((incoming.receive() as Frame.Text).readText())
            if (m !is Message.Placement && m !is Message.GuestInfo && m !is Message.Theme) return m
        }
    }

    @Test
    fun uploadPushReplaceAndReset() = testApplication {
        val media = Files.createTempDirectory("media").toFile()
        val dataDir = File(media, "data")
        val fleet = Fleet()
        application { hubModule(fleet, media, StandbyStore(dataDir), admin = admin) }
        val cookie = signIn()
        val client = createClient { install(WebSockets) }
        val logo = ByteArray(300_000) { (it * 7).toByte() }.also { byteArrayOf(-119, 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(it) }

        client.webSocket("/ws") {
            send(Frame.Text(Message.TvConnect(TvHello("tv1", "sim", "1")).encode()))
            assertNull(assertIs<Message.Standby>(next()).info, "no standby yet")

            // Upload a logo: the connected TV is told right away.
            val up = client.put("/admin/api/standby") {
                header(HttpHeaders.Cookie, cookie); contentType(ContentType.Image.PNG); header("X-File-Name", "acme-logo.png"); setBody(logo)
            }
            assertEquals(HttpStatusCode.OK, up.status, up.bodyAsText())
            val info = assertIs<Message.Standby>(next()).info!!
            assertEquals(StandbyInfo.Kind.IMAGE, info.kind)
            assertEquals(logo.size.toLong(), info.sizeBytes)
            assertEquals("acme-logo.png", info.fileName)
            val served = client.get(info.path)
            assertContentEquals(logo, served.bodyAsBytes())
            // Served as what it was uploaded as, never sniffed as something else.
            assertEquals("image/png", served.headers[HttpHeaders.ContentType])
            assertEquals("nosniff", served.headers["X-Content-Type-Options"])

            // Replacing it changes the version; the old URL is gone.
            client.put("/admin/api/standby") { header(HttpHeaders.Cookie, cookie); contentType(ContentType.Video.MP4); setBody(ByteArray(1000) { 1 }.also { "ftyp".toByteArray().copyInto(it, 4) }) }
            val video = assertIs<Message.Standby>(next()).info!!
            assertEquals(StandbyInfo.Kind.VIDEO, video.kind)
            assertTrue(video.version != info.version)
            assertEquals(HttpStatusCode.NotFound, client.get(info.path).status)

            // Reset to default.
            assertEquals(HttpStatusCode.OK, client.delete("/admin/api/standby") { header(HttpHeaders.Cookie, cookie) }.status)
            assertNull(assertIs<Message.Standby>(next()).info)
        }
    }

    @Test
    fun rejectsWrongTypeAndSurvivesRestart() = testApplication {
        val dataDir = Files.createTempDirectory("data").toFile()
        val store = StandbyStore(dataDir)
        application { hubModule(Fleet(), dataDir, store, admin = admin) }
        val cookie = signIn()
        val bad = client.put("/admin/api/standby") { header(HttpHeaders.Cookie, cookie); contentType(ContentType.Application.Pdf); setBody(ByteArray(10)) }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertTrue("PNG" in bad.bodyAsText())
        assertEquals(HttpStatusCode.BadRequest, client.put("/admin/api/standby") { header(HttpHeaders.Cookie, cookie); contentType(ContentType.Image.JPEG); setBody(ByteArray(0)) }.status)

        // A file that isn't what it says (an SVG sent as a PNG) would be a blank screen: refused.
        val svg = client.put("/admin/api/standby") { header(HttpHeaders.Cookie, cookie); contentType(ContentType.Image.PNG); setBody("<svg xmlns=\"http://www.w3.org/2000/svg\"/>") }
        assertEquals(HttpStatusCode.BadRequest, svg.status)
        assertTrue("isn't a real PNG" in svg.bodyAsText(), svg.bodyAsText())
        assertNull(store.current)

        client.put("/admin/api/standby") { header(HttpHeaders.Cookie, cookie); contentType(ContentType.Image.JPEG); setBody(byteArrayOf(-1, -40, -1, 3, 3, 3, 3, 3, 3, 3)) }
        val reloaded = StandbyStore(dataDir).current!!
        assertEquals("image/jpeg", reloaded.contentType)
        assertEquals(listOf("standby-${reloaded.version}", "standby.json"), dataDir.list()!!.filter { it.startsWith("standby") }.sorted())
    }

    @Test
    fun onlyTheAdminPageChangesIt() = testApplication {
        val dataDir = Files.createTempDirectory("data").toFile()
        val store = StandbyStore(dataDir)
        application { hubModule(Fleet(), dataDir, store, admin = admin) }
        val png = byteArrayOf(-119, 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)
        // The old open address (the tablet used it) is gone.
        assertEquals(HttpStatusCode.NotFound, client.put("/api/standby") { contentType(ContentType.Image.PNG); setBody(png) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/standby").status)
        // Without signing in: refused.
        assertEquals(HttpStatusCode.Unauthorized, client.put("/admin/api/standby") { contentType(ContentType.Image.PNG); setBody(png) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/admin/api/standby").status)
        assertNull(store.current)
    }
}
