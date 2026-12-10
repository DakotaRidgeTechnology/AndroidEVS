package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.setCookie
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RebootTest {
    /** Records what it was asked to restart instead of running adb. */
    private class FakeRebooter : Rebooter() {
        val asked = mutableListOf<String>()
        override fun reboot(address: String): String? { asked += address; return null }
        val dolby = mutableListOf<Pair<String, Boolean>>()
        override fun dolbyVision(address: String, on: Boolean): String? { dolby += address to on; return null }
    }

    @Test
    fun fullKioskRestartsItselfOthersGoOverAdb() = testApplication {
        val dir = Files.createTempDirectory("reboot").toFile()
        val rebooter = FakeRebooter()
        val admin = AdminContext(
            auth = AdminAuth(File(dir, "data")),
            apps = Apps(File(dir, "apps"), File(dir, "data/github-token")),
            provisioner = null,
            settingsFile = File(dir, "data/settings.json"),
            rebooter = rebooter,
        )
        val fleet = Fleet()
        application { hubModule(fleet, dir, StandbyStore(File(dir, "data")), admin = admin) }
        val setup = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        val cookie = "$ADMIN_COOKIE=" + setup.setCookie().single { it.name == ADMIN_COOKIE }.value
        val ws = createClient { install(WebSockets) }

        // Without signing in: refused.
        assertEquals(HttpStatusCode.Unauthorized, client.post("/admin/api/reboot") { setBody("""{"ids":["kiosk"]}""") }.status)

        ws.webSocket("/ws") {
            send(Frame.Text(Message.TvConnect(TvHello("kiosk", "sim", "1", fullKiosk = true)).encode()))
            ws.webSocket("/ws") {
                val limited = this
                limited.send(Frame.Text(Message.TvConnect(TvHello("limited", "sim", "1")).encode()))
                while (fleet.snapshot().count { it.online } < 2) kotlinx.coroutines.delay(20)

                val r = client.post("/admin/api/reboot") { header(HttpHeaders.Cookie, cookie); setBody("""{"ids":["kiosk","limited"]}""") }
                assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
                val body = r.bodyAsText()
                assertTrue("\"ok\":true" in body && "over adb" in body, body)
                assertTrue("\"ok\":false" !in body, body)
            }
            // The full-kiosk player was told to restart itself...
            withTimeout(5000) {
                while (true) {
                    val m = decodeMessage((incoming.receive() as Frame.Text).readText())
                    if (m == Message.Reboot) break
                }
            }
        }
        // ...and only the other box went over adb.
        assertEquals(1, rebooter.asked.size)
    }

    @Test
    fun dolbyVisionGoesToEachBoxOverAdb() = testApplication {
        val dir = Files.createTempDirectory("dolby").toFile()
        val rebooter = FakeRebooter()
        val admin = AdminContext(
            auth = AdminAuth(File(dir, "data")),
            apps = Apps(File(dir, "apps"), File(dir, "data/github-token")),
            provisioner = null,
            settingsFile = File(dir, "data/settings.json"),
            rebooter = rebooter,
        )
        val fleet = Fleet()
        application { hubModule(fleet, dir, StandbyStore(File(dir, "data")), admin = admin) }
        val setup = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        val cookie = "$ADMIN_COOKIE=" + setup.setCookie().single { it.name == ADMIN_COOKIE }.value
        assertEquals(HttpStatusCode.Unauthorized, client.post("/admin/api/dolby-vision") { setBody("""{"ids":["a"],"on":false}""") }.status)
        createClient { install(WebSockets) }.webSocket("/ws") {
            send(Frame.Text(Message.TvConnect(TvHello("a", "sim", "1")).encode()))
            while (fleet.snapshot().none { it.online }) kotlinx.coroutines.delay(20)
            val r = client.post("/admin/api/dolby-vision") { header(HttpHeaders.Cookie, cookie); setBody("""{"ids":["a","nope"],"on":false}""") }
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            assertTrue("\"ok\":true" in r.bodyAsText(), r.bodyAsText())
        }
        assertEquals(1, rebooter.dolby.size)
        assertEquals(false, rebooter.dolby.single().second)
    }

    @Test
    fun theDolbyCommandsUndoEachOther() {
        val keys = { l: List<String> -> l.map { it.split(" ")[3] }.toSet() }
        assertEquals(keys(Rebooter.DV_OFF), keys(Rebooter.DV_ON))
        assertTrue("settings put global hdr_conversion_mode 3" in Rebooter.DV_OFF)
        assertTrue("settings put global hdr_conversion_mode 2" in Rebooter.DV_ON)
    }

    @Test
    fun stopSendsAScreenBackToStandby() = testApplication {
        val dir = Files.createTempDirectory("stop").toFile()
        val admin = AdminContext(AdminAuth(File(dir, "data")), Apps(File(dir, "apps"), File(dir, "data/github-token")), null, File(dir, "data/settings.json"))
        val fleet = Fleet()
        application { hubModule(fleet, dir, StandbyStore(File(dir, "data")), admin = admin) }
        val setup = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        val cookie = "$ADMIN_COOKIE=" + setup.setCookie().single { it.name == ADMIN_COOKIE }.value
        assertEquals(HttpStatusCode.Unauthorized, client.post("/admin/api/stop") { setBody("{}") }.status)
        // Nothing online: said so.
        assertEquals(HttpStatusCode.BadRequest, client.post("/admin/api/stop") { header(HttpHeaders.Cookie, cookie); setBody("{}") }.status)

        createClient { install(WebSockets) }.webSocket("/ws") {
            send(Frame.Text(Message.TvConnect(TvHello("p1", "sim", "1")).encode()))
            while (fleet.snapshot().none { it.online }) kotlinx.coroutines.delay(20)
            val r = client.post("/admin/api/stop") { header(HttpHeaders.Cookie, cookie); setBody("""{"tv":"p1"}""") }
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            withTimeout(5000) {
                while (true) if (decodeMessage((incoming.receive() as Frame.Text).readText()) == Message.StopPlayback) break
            }
        }
    }
}
