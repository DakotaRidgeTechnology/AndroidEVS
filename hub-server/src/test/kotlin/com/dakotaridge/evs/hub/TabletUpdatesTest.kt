package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TabletUpdatesTest {
    @Test
    fun theWindowCanRunPastMidnight() {
        val night = Message.TabletUpdates(22 * 60, 5 * 60)
        assertTrue(night.includes(23 * 60)); assertTrue(night.includes(0)); assertTrue(night.includes(4 * 60 + 59))
        assertFalse(night.includes(5 * 60)); assertFalse(night.includes(12 * 60)); assertFalse(night.includes(21 * 60 + 59))
        val lunch = Message.TabletUpdates(12 * 60, 13 * 60)
        assertTrue(lunch.includes(12 * 60 + 30)); assertFalse(lunch.includes(13 * 60)); assertFalse(lunch.includes(0))
    }

    @Test
    fun tabletsHearTheWindowAndTheUpdateButton() = testApplication {
        val dir = Files.createTempDirectory("tabletupdates").toFile()
        val admin = AdminContext(
            auth = AdminAuth(File(dir, "data")),
            apps = Apps(File(dir, "apps"), File(dir, "data/github-token")),
            provisioner = null,
            settingsFile = File(dir, "data/settings.json"),
        )
        val fleet = Fleet()
        application { hubModule(fleet, dir, StandbyStore(File(dir, "data")), admin = admin) }
        val setup = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        val cookie = "$ADMIN_COOKIE=" + setup.setCookie().single { it.name == ADMIN_COOKIE }.value

        assertEquals(HttpStatusCode.Unauthorized, client.put("/admin/api/tablet-updates") { setBody("""{"from":"01:00","to":"02:00"}""") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/admin/api/tablets/update").status)

        // Nonsense times are refused.
        for (bad in listOf("""{"from":"25:00","to":"02:00"}""", """{"from":"1am","to":"02:00"}""", """{"from":"02:00","to":"02:00"}""")) {
            val r = client.put("/admin/api/tablet-updates") { header(HttpHeaders.Cookie, cookie); setBody(bad) }
            assertTrue(r.bodyAsText().contains("\"ok\":false"), bad)
        }
        // No tablet app on the hub yet.
        assertTrue(client.post("/admin/api/tablets/update") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("no tablet app"))
        File(dir, "apps").mkdirs(); admin.apps.tablet.writeText("apk")
        assertTrue(client.post("/admin/api/tablets/update") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("No tablet"))

        val ws = createClient { install(WebSockets) }
        ws.webSocket("/ws") {
            suspend fun <T : Message> next(type: Class<T>): T = withTimeout(5_000) {
                while (true) {
                    val m = decodeMessage((incoming.receive() as Frame.Text).readText())
                    if (type.isInstance(m)) return@withTimeout type.cast(m)
                }
                @Suppress("UNREACHABLE_CODE") error("")
            }
            send(Frame.Text(Message.ControllerConnect("tablet").encode()))
            assertEquals(Message.TabletUpdates(22 * 60, 5 * 60), next(Message.TabletUpdates::class.java))

            val saved = client.put("/admin/api/tablet-updates") { header(HttpHeaders.Cookie, cookie); setBody("""{"from":"1:30","to":"04:00"}""") }
            assertTrue(saved.bodyAsText().contains("\"ok\":true"))
            assertEquals(Message.TabletUpdates(90, 240), next(Message.TabletUpdates::class.java))
            assertTrue(File(dir, "data/tablet-updates.json").exists())
            assertEquals(Message.TabletUpdates(90, 240), loadTabletUpdates(admin.settingsFile))

            val r = client.post("/admin/api/tablets/update") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
            assertTrue(r.contains("\"tablets\":1"), r)
            next(Message.UpdateTabletApp::class.java)
        }
    }
}
