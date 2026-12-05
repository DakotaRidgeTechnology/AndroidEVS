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
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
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
        application { hubModule(fleet, media, StandbyStore(dataDir)) }
        val client = createClient { install(WebSockets) }
        val logo = ByteArray(300_000) { (it * 7).toByte() }

        client.webSocket("/ws") {
            send(Frame.Text(Message.TvConnect(TvHello("tv1", "sim", "1")).encode()))
            assertNull(assertIs<Message.Standby>(next()).info, "no standby yet")

            // Upload a logo: the connected TV is told right away.
            val up = client.put("/api/standby") {
                contentType(ContentType.Image.PNG); header("X-File-Name", "acme-logo.png"); setBody(logo)
            }
            assertEquals(HttpStatusCode.OK, up.status, up.bodyAsText())
            val info = assertIs<Message.Standby>(next()).info!!
            assertEquals(StandbyInfo.Kind.IMAGE, info.kind)
            assertEquals(logo.size.toLong(), info.sizeBytes)
            assertEquals("acme-logo.png", info.fileName)
            assertContentEquals(logo, client.get(info.path).bodyAsBytes())

            // Replacing it changes the version; the old URL is gone.
            client.put("/api/standby") { contentType(ContentType.Video.MP4); setBody(ByteArray(1000) { 1 }) }
            val video = assertIs<Message.Standby>(next()).info!!
            assertEquals(StandbyInfo.Kind.VIDEO, video.kind)
            assertTrue(video.version != info.version)
            assertEquals(HttpStatusCode.NotFound, client.get(info.path).status)

            // Reset to default.
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/standby").status)
            assertNull(assertIs<Message.Standby>(next()).info)
        }
    }

    @Test
    fun rejectsWrongTypeAndSurvivesRestart() = testApplication {
        val dataDir = Files.createTempDirectory("data").toFile()
        val store = StandbyStore(dataDir)
        application { hubModule(Fleet(), dataDir, store) }
        val bad = client.put("/api/standby") { contentType(ContentType.Application.Pdf); setBody(ByteArray(10)) }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertTrue("PNG" in bad.bodyAsText())
        assertEquals(HttpStatusCode.BadRequest, client.put("/api/standby") { contentType(ContentType.Image.JPEG); setBody(ByteArray(0)) }.status)

        client.put("/api/standby") { contentType(ContentType.Image.JPEG); setBody(ByteArray(10) { 3 }) }
        val reloaded = StandbyStore(dataDir).current!!
        assertEquals("image/jpeg", reloaded.contentType)
        assertEquals(listOf("standby-${reloaded.version}", "standby.json"), dataDir.list()!!.filter { it.startsWith("standby") }.sorted())
    }
}
