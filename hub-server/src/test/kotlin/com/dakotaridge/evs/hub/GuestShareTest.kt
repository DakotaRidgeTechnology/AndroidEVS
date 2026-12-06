package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zones
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.setCookie
import io.ktor.server.engine.connector
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuestShareTest {
    private class Tv : Peer {
        val got = mutableListOf<Message>()
        override fun send(message: Message) { got += message }
        inline fun <reified T : Message> last(): T? = got.filterIsInstance<T>().lastOrNull()
    }

    private val guestBase = "http://localhost:8443"

    /** Hub with three TVs: two in Perimeter, one at the front desk (guests off by default). */
    private fun ApplicationTestBuilder.hub(
        access: GuestAccess, media: File = Files.createTempDirectory("media").toFile(),
        hdmi: HdmiInputs? = null, relay: Relay? = null,
    ): Map<String, Tv> {
        engine {
            connector { port = 8080; host = "localhost" }
            connector { port = 8443; host = "localhost" }
        }
        val fleet = Fleet()
        val tvs = listOf("p1", "p2", "fd").associateWith { Tv() }
        tvs.forEach { (id, tv) -> fleet.tvConnected(TvHello(id, "onn", "1"), tv) }
        fleet.handleControl(Message.AssignTv("p1", "Perimeter 1", Zones.PERIMETER))
        fleet.handleControl(Message.AssignTv("p2", "Perimeter 2", Zones.PERIMETER))
        fleet.handleControl(Message.AssignTv("fd", "Front desk", Zones.FRONT_DESK))
        application { hubModule(fleet, media, guestPort = 8443, publicHost = "connect.example.test", guests = access, relay = relay, hdmi = hdmi) }
        return tvs
    }

    private suspend fun ApplicationTestBuilder.join(code: String): HttpResponse =
        client.post("$guestBase/guest/api/join") { contentType(ContentType.Application.Json); setBody("""{"code":"$code"}""") }

    private suspend fun ApplicationTestBuilder.cookie(access: GuestAccess): String {
        val r = join(access.code)
        assertEquals(HttpStatusCode.OK, r.status)
        return "$GUEST_COOKIE=" + r.setCookie().single { it.name == GUEST_COOKIE }.value
    }

    @Test
    fun screensShowTheCodeOnlyWhereGuestsMayShare() = testApplication {
        val access = GuestAccess()
        val tvs = hub(access)
        startApplication()
        assertEquals(Message.GuestInfo("connect.example.test", access.code), tvs.getValue("p1").last<Message.GuestInfo>())
        assertNull(tvs.getValue("fd").last<Message.GuestInfo>()!!.code)
        access.rotate()
        assertEquals(access.code, tvs.getValue("p2").last<Message.GuestInfo>()!!.code)
    }

    @Test
    fun wrongCodeIsRefusedAndNothingWorksWithoutJoining() = testApplication {
        val access = GuestAccess()
        hub(access)
        val wrong = if (access.code == "1234") "4321" else "1234"
        assertEquals(HttpStatusCode.Forbidden, join(wrong).status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("$guestBase/guest/api/screens").status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("$guestBase/guest/api/link") { setBody("""{"zone":"perimeter","link":"https://example.com"}""") }.status)
    }

    @Test
    fun guestSharesALinkToAZoneAndStopsIt() = testApplication {
        val access = GuestAccess()
        val tvs = hub(access)
        val c = cookie(access)
        val screens = client.get("$guestBase/guest/api/screens") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        assertTrue("Perimeter 2" in screens && "Front desk" !in screens, screens)

        val r = client.post("$guestBase/guest/api/link") {
            header(HttpHeaders.Cookie, c); contentType(ContentType.Application.Json)
            setBody("""{"zone":"perimeter","link":"https://youtu.be/dQw4w9WgXcQ"}""")
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        for (id in listOf("p1", "p2")) assertEquals(MediaSource.YouTube("dQw4w9WgXcQ"), tvs.getValue(id).last<Message.Play>()!!.source)
        assertNull(tvs.getValue("fd").last<Message.Play>())

        client.post("$guestBase/guest/api/stop") { header(HttpHeaders.Cookie, c); setBody("""{"zone":"perimeter"}""") }
        assertIs<Message.StopPlayback>(tvs.getValue("p1").got.last())
    }

    @Test
    fun guestsPlayADifferentLibraryVideoOnEachScreen() = testApplication {
        val media = Files.createTempDirectory("media").toFile()
        // Uploaded on the admin page earlier (kept on disk; the hub reads them at start).
        val lib = VideoLibrary(File(media, "library"))
        val lake = kotlinx.coroutines.runBlocking { lib.add("video/mp4", "lake-house_walkthrough.mp4", 4, io.ktor.utils.io.ByteReadChannel(byteArrayOf(1, 2, 3, 4))) }
        val farm = kotlinx.coroutines.runBlocking { lib.add("video/mp4", "Farmhouse.mp4", 4, io.ktor.utils.io.ByteReadChannel(byteArrayOf(5, 6, 7, 8))) }
        val staff = kotlinx.coroutines.runBlocking { lib.add("video/mp4", "Staff only.mp4", 4, io.ktor.utils.io.ByteReadChannel(byteArrayOf(9))) }
        lib.setGuests(staff.id, false)
        val access = GuestAccess()
        val tvs = hub(access, media)
        val c = cookie(access)

        val screens = client.get("$guestBase/guest/api/screens") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        assertTrue("lake house walkthrough" in screens && "Farmhouse" in screens, screens)
        assertTrue("Staff only" !in screens, "hidden from guests: $screens")

        suspend fun play(tv: String, video: String) = client.post("$guestBase/guest/api/video") {
            header(HttpHeaders.Cookie, c); contentType(ContentType.Application.Json); setBody("""{"tv":"$tv","video":"$video"}""")
        }
        assertEquals(HttpStatusCode.OK, play("p1", lake.id).status)
        assertEquals(HttpStatusCode.OK, play("p2", farm.id).status)
        val p1 = tvs.getValue("p1").last<Message.Play>()!!
        assertEquals(MediaSource.HubFile("library/${lake.id}.mp4", "lake house walkthrough"), p1.source)
        assertTrue(p1.loop, "walkthroughs loop")
        assertEquals(MediaSource.HubFile("library/${farm.id}.mp4", "Farmhouse"), tvs.getValue("p2").last<Message.Play>()!!.source)
        // The screens fetch it from the hub's media folder.
        assertEquals(HttpStatusCode.OK, client.get("http://localhost:8080/media/library/${lake.id}.mp4").status)

        assertEquals(HttpStatusCode.NotFound, play("p1", staff.id).status)
        assertEquals(HttpStatusCode.Forbidden, play("fd", lake.id).status)
    }

    @Test
    fun tabletsGetTheWholeLibraryOnConnectAndOnEveryChange() = testApplication {
        val media = Files.createTempDirectory("media").toFile()
        val lib = VideoLibrary(File(media, "library"))
        val lake = kotlinx.coroutines.runBlocking { lib.add("video/mp4", "Lake house.mp4", 1, io.ktor.utils.io.ByteReadChannel(byteArrayOf(1))) }
        lib.setGuests(lake.id, false) // staff see every video, guests or not
        val fleet = Fleet()
        application { hubModule(fleet, media, library = lib) }
        startApplication()
        val tablet = Tv()
        fleet.controllerConnected(tablet)
        assertEquals(listOf(LibraryVideo(lake.id, "Lake house", "library/${lake.id}.mp4", sizeBytes = 1)), tablet.last<Message.Library>()!!.videos)

        val farm = lib.add("video/mp4", "Farmhouse.mp4", 1, io.ktor.utils.io.ByteReadChannel(byteArrayOf(2)))
        lib.rename(lake.id, "Lake house, phase 2")
        lib.move(farm.id, -1)
        assertEquals(listOf("Farmhouse", "Lake house, phase 2"), tablet.last<Message.Library>()!!.videos.map { it.title })
        lib.delete(farm.id)
        assertEquals(listOf(lake.id), tablet.last<Message.Library>()!!.videos.map { it.id })
    }

    @Test
    fun guestCannotShareToAZoneClosedToGuestsOrPlayLibraryFiles() = testApplication {
        val access = GuestAccess()
        hub(access)
        val c = cookie(access)
        val toDesk = client.post("$guestBase/guest/api/link") { header(HttpHeaders.Cookie, c); setBody("""{"tv":"fd","link":"https://example.com"}""") }
        assertEquals(HttpStatusCode.Forbidden, toDesk.status)
        val library = client.post("$guestBase/guest/api/link") { header(HttpHeaders.Cookie, c); setBody("""{"zone":"perimeter","link":"hub:reel.mp4"}""") }
        assertEquals(HttpStatusCode.BadRequest, library.status)
        // HDMI inputs and live streams only through /input, which checks the admin's choice.
        for (link in listOf("hdmi 2", "hdmi", "reel.mp4")) {
            val r = client.post("$guestBase/guest/api/link") { header(HttpHeaders.Cookie, c); setBody("""{"zone":"perimeter","link":"$link"}""") }
            assertEquals(HttpStatusCode.BadRequest, r.status, link)
        }
    }

    @Test
    fun uploadedPhotoShowsOnOneScreen() = testApplication {
        val access = GuestAccess()
        val media = Files.createTempDirectory("media").toFile()
        val tvs = hub(access, media)
        val c = cookie(access)
        val r = client.put("$guestBase/guest/api/upload?tv=p2&name=slide.jpg") {
            header(HttpHeaders.Cookie, c); contentType(ContentType.Image.JPEG); setBody(ByteArray(2048) { 7 })
        }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        val shown = assertIs<MediaSource.HubImage>(tvs.getValue("p2").last<Message.Play>()!!.source)
        assertEquals("slide.jpg", shown.title)
        assertEquals(2048, File(media, shown.path).length())
        assertNull(tvs.getValue("p1").last<Message.Play>())

        val exe = client.put("$guestBase/guest/api/upload?tv=p2") { header(HttpHeaders.Cookie, c); contentType(ContentType.Application.OctetStream); setBody(ByteArray(10)) }
        assertEquals(HttpStatusCode.UnsupportedMediaType, exe.status)
    }

    @Test
    fun guestApiOnTheGuestPortButNotTheControlApi() = testApplication {
        val access = GuestAccess()
        hub(access)
        assertEquals(HttpStatusCode.NotFound, client.post("$guestBase/api/guest/rotate").status)
        assertEquals(HttpStatusCode.NotFound, client.get("$guestBase/api/guest").status)
        assertTrue("code ${access.code}" in client.get("http://localhost:8080/api/guest").bodyAsText())
        assertEquals(HttpStatusCode.OK, client.post("http://localhost:8080/api/zones/front_desk/guests?on=true").status)
        val c = cookie(access)
        assertTrue("Front desk" in client.get("$guestBase/guest/api/screens") { header(HttpHeaders.Cookie, c) }.bodyAsText())
    }

    @Test
    fun guessingIsLimitedAndTheCodeChangesDaily() {
        var now = 0L
        var day = LocalDate.of(2026, 12, 5)
        val a = GuestAccess(clock = { now }, today = { day })
        val wrong = if (a.code == "1111") "2222" else "1111"
        repeat(GuestAccess.PER_ADDRESS) { assertEquals(GuestAccess.Join.WrongCode, a.join(wrong, "10.9.0.5")) }
        assertIs<GuestAccess.Join.Wait>(a.join(a.code, "10.9.0.5"))      // even the right code, for a while
        assertIs<GuestAccess.Join.Ok>(a.join(a.code, "10.9.0.6"))        // another device is fine
        now += GuestAccess.WINDOW_MS + 1
        val token = (a.join(a.code, "10.9.0.5") as GuestAccess.Join.Ok).token
        assertTrue(a.isValid(token))

        val before = a.code
        day = day.plusDays(1)
        assertTrue(!a.isValid(token))
        assertNotEquals(before, a.code)
    }

    /** A /sys with one USB capture card. */
    private fun oneCard(): File {
        val sys = Files.createTempDirectory("sys").toFile()
        val dev = File(sys, "devices/pci0000:00/usb2/2-1/2-1:1.0").apply { mkdirs() }
        val node = File(sys, "class/video4linux/video0").apply { mkdirs() }
        File(node, "index").writeText("0\n"); File(node, "name").writeText("Cam Link 4K\n")
        Files.createSymbolicLink(File(node, "device").toPath(), dev.toPath())
        return sys
    }

    @Test
    fun guestsSeeOnlyTheHdmiInputsTheAdminAllows() = testApplication {
        val access = GuestAccess()
        val data = Files.createTempDirectory("data").toFile()
        val hdmi = HdmiInputs(sysfs = oneCard(), namesFile = File(data, "hdmi-names.json"), gst = "/bin/true")
        hdmi.rename("hdmi-1", "Conference PC")
        val tvs = hub(access, hdmi = hdmi, relay = Relay(api = "http://127.0.0.1:1", whip = "http://127.0.0.1:1"))
        val c = cookie(access)
        suspend fun screens() = client.get("$guestBase/guest/api/screens") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        suspend fun show(input: String, zone: String) = client.post("$guestBase/guest/api/input") {
            header(HttpHeaders.Cookie, c); contentType(ContentType.Application.Json)
            setBody("""{"zone":"$zone","input":"$input"}""")
        }

        assertTrue("Conference PC" !in screens())                          // not allowed yet
        assertEquals(HttpStatusCode.Forbidden, show("hdmi-1", Zones.PERIMETER).status)

        hdmi.setGuests("hdmi-1", true)
        assertTrue("Conference PC" in screens())
        assertEquals(HttpStatusCode.OK, show("hdmi-1", Zones.PERIMETER).status)
        val src = assertIs<MediaSource.LiveStream>(tvs.getValue("p1").last<Message.Play>()!!.source)
        assertEquals("hdmi-1", src.path); assertEquals("Conference PC", src.title)
        assertNull(tvs.getValue("fd").last<Message.Play>())                // front desk isn't open to guests
        assertEquals(HttpStatusCode.Forbidden, show("hdmi-1", Zones.FRONT_DESK).status)
        assertEquals(HttpStatusCode.Forbidden, show("hdmi-2", Zones.PERIMETER).status)  // no such card

        assertTrue(HdmiInputs(sysfs = oneCard(), namesFile = File(data, "hdmi-names.json")).guestsAllowed("hdmi-1")) // kept
    }
}
