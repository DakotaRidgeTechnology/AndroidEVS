package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.decodeMessage
import com.dakotaridge.evs.protocol.encode
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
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
import kotlin.test.assertTrue

class PowerSchedulesAdminTest {
    @Test
    fun theAdminPageSetsTheSameScheduleTheTabletSees() = testApplication {
        val dir = Files.createTempDirectory("powersched").toFile()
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
        val body = """[{"id":"zone-lobby","target":{"type":"zone","zone":"lobby"},"onAt":"07:15","offAt":"18:45","days":[1,2,3,4,5,9],"enabled":true}]"""

        assertEquals(HttpStatusCode.Unauthorized, client.put("/admin/api/power-schedules") { setBody(body) }.status)
        for (bad in listOf(
            body.replace("07:15", "7am"),
            body.replace("[1,2,3,4,5,9]", "[]"),
            body.replace("18:45", "07:15"),
            "nonsense",
        )) {
            val r = client.put("/admin/api/power-schedules") { header(HttpHeaders.Cookie, cookie); setBody(bad) }
            assertTrue("\"ok\":false" in r.bodyAsText(), bad)
        }

        createClient { install(WebSockets) }.webSocket("/ws") {
            send(Frame.Text(Message.ControllerConnect("tablet").encode()))
            val r = client.put("/admin/api/power-schedules") { header(HttpHeaders.Cookie, cookie); setBody(body) }
            assertTrue("\"ok\":true" in r.bodyAsText(), r.bodyAsText())
            val seen = withTimeout(5_000) {
                while (true) {
                    val m = decodeMessage((incoming.receive() as Frame.Text).readText())
                    if (m is Message.Schedules && m.schedules.isNotEmpty()) return@withTimeout m
                }
                @Suppress("UNREACHABLE_CODE") error("")
            }
            val s = seen.schedules.single()
            assertEquals(Target.InZone("lobby"), s.target)
            assertEquals("07:15" to "18:45", s.onAt to s.offAt)
            assertEquals(setOf(1, 2, 3, 4, 5), s.days) // day 9 dropped
        }
        val state = client.get("/admin/api/state") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
        assertTrue("\"powerSchedules\":[{\"id\":\"zone-lobby\"" in state, state)
    }
}
