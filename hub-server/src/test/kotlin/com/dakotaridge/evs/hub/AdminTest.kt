package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zones
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.setCookie
import io.ktor.server.engine.connector
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminTest {
    private class Tv : Peer {
        val got = mutableListOf<Message>()
        override fun send(message: Message) { got += message }
    }

    private val dir: File = Files.createTempDirectory("admin").toFile()
    private val fleet = Fleet()
    private val tv = Tv()
    private val log = File(dir, "provisioned")
    private val script = File(dir, "provision-tv.sh").apply {
        writeText("echo \"$@\" >> '${log.path}'\necho Done.\n")
    }
    private val ctx = AdminContext(
        auth = AdminAuth(File(dir, "data")),
        apps = Apps(File(dir, "apps"), File(dir, "data/github-token")),
        provisioner = Provisioner(script, File(dir, "reports")),
        settingsFile = File(dir, "data/settings.json"),
    )

    private fun ApplicationTestBuilder.hub() {
        engine {
            connector { port = 8080; host = "localhost" }
            connector { port = 8443; host = "localhost" }
        }
        fleet.tvConnected(TvHello("p1", "onn", "0.1.0+abc1234"), tv, "10.0.1.164")
        fleet.handleControl(Message.AssignTv("p1", "Perimeter 2", Zones.PERIMETER))
        application { hubModule(fleet, File(dir, "media").apply { mkdirs() }, guestPort = 8443, publicHost = "connect.example.test", admin = ctx) }
    }

    private suspend fun ApplicationTestBuilder.signIn(): String {
        val r = client.post("http://localhost:8080/admin/api/setup") { setBody("""{"code":"${ctx.auth.setupCode()}","password":"correct horse"}""") }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return "$ADMIN_COOKIE=" + r.setCookie().single { it.name == ADMIN_COOKIE }.value
    }

    @Test
    fun setupNeedsTheCodeAndEverythingNeedsSigningIn() = testApplication {
        hub()
        assertEquals(HttpStatusCode.Unauthorized, client.get("http://localhost:8080/admin/api/state").status)
        val wrong = client.post("http://localhost:8080/admin/api/setup") { setBody("""{"code":"NOPE","password":"correct horse"}""") }
        assertEquals(HttpStatusCode.Forbidden, wrong.status)
        val c = signIn()
        val state = client.get("http://localhost:8080/admin/api/state") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        assertTrue("\"address\":\"10.0.1.164\"" in state && "0.1.0+abc1234" in state, state)
        // Not from the guest network.
        assertEquals(HttpStatusCode.NotFound, client.get("http://localhost:8443/admin").status)
        assertEquals(HttpStatusCode.NotFound, client.post("http://localhost:8443/admin/api/login") { setBody("{}") }.status)
        // A later sign-in uses the password; setup codes no longer change it.
        assertEquals(HttpStatusCode.Forbidden, client.post("http://localhost:8080/admin/api/login") { setBody("""{"password":"wrong one!"}""") }.status)
        assertEquals(HttpStatusCode.OK, client.post("http://localhost:8080/admin/api/login") { setBody("""{"password":"correct horse"}""") }.status)
    }

    @Test
    fun coloursGoToTheScreensAndTheGuestPageAndAreKept() = testApplication {
        hub()
        val c = signIn()
        val r = client.post("http://localhost:8080/admin/api/theme") { header(HttpHeaders.Cookie, c); setBody("""{"accent":"#C2410C","background":"#101010"}""") }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals(Message.Theme("#c2410c", "#101010"), tv.got.filterIsInstance<Message.Theme>().last())
        assertTrue("#c2410c" in client.get("http://localhost:8443/").bodyAsText())
        assertEquals(Message.Theme("#c2410c", "#101010"), loadTheme(ctx.settingsFile))
        assertEquals(HttpStatusCode.BadRequest, client.post("http://localhost:8080/admin/api/theme") { header(HttpHeaders.Cookie, c); setBody("""{"accent":"red","background":"#101010"}""") }.status)
    }

    @Test
    fun uploadedPlayerIsInstalledOnScreensByTheProvisioningScript() = testApplication {
        hub()
        val c = signIn()
        val none = client.post("http://localhost:8080/admin/api/provision") { header(HttpHeaders.Cookie, c); setBody("""{"ids":["p1"]}""") }
        assertTrue("no player" in none.bodyAsText())
        val notApk = client.put("http://localhost:8080/admin/api/apps/upload?which=player") { header(HttpHeaders.Cookie, c); setBody("hello") }
        assertEquals(HttpStatusCode.BadRequest, notApk.status)
        val apk = byteArrayOf(0x50, 0x4b, 3, 4) + ByteArray(100)
        assertEquals(HttpStatusCode.OK, client.put("http://localhost:8080/admin/api/apps/upload?which=player") { header(HttpHeaders.Cookie, c); setBody(apk) }.status)
        assertEquals(HttpStatusCode.OK, client.post("http://localhost:8080/admin/api/provision") { header(HttpHeaders.Cookie, c); setBody("""{"ids":["p1"]}""") }.status)
        var job = ""
        repeat(50) { job = client.get("http://localhost:8080/admin/api/provision") { header(HttpHeaders.Cookie, c) }.bodyAsText(); if ("\"running\":false" in job) return@repeat; Thread.sleep(100) }
        assertTrue("\"ok\":true" in job, job)
        val args = log.readText().trim()
        assertTrue(args.startsWith("10.0.1.164 --name Perimeter 2 --apk ") && args.endsWith("--zone perimeter"), args)
        // The tablet app is downloadable on the LAN once present.
        assertEquals(HttpStatusCode.NotFound, client.get("http://localhost:8080/apps/controller-tablet.apk").status)
        assertEquals(HttpStatusCode.OK, client.get("http://localhost:8080/apps/tv-player.apk").status)
    }

    @Test
    fun guestSettingsFromTheAdminPage() = testApplication {
        hub()
        val c = signIn()
        val before = client.get("http://localhost:8080/admin/api/state") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        val code = Regex("\"code\":\"(\\d{4})\"").find(before)!!.groupValues[1]
        client.post("http://localhost:8080/admin/api/guest/rotate") { header(HttpHeaders.Cookie, c) }
        val after = client.get("http://localhost:8080/admin/api/state") { header(HttpHeaders.Cookie, c) }.bodyAsText()
        assertFalse("\"code\":\"$code\"" in after)
        client.post("http://localhost:8080/admin/api/zone-guests") { header(HttpHeaders.Cookie, c); setBody("""{"id":"perimeter","on":false}""") }
        assertEquals(null, tv.got.filterIsInstance<Message.GuestInfo>().last().code)
    }
}
