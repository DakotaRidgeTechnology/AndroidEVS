package com.dakotaridge.evs.hub

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.setCookie
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuestNameTest {
    @Test
    fun onlyPlainHostNamesAreAsked() {
        assertEquals("connect.example.com", GuestName.normalize(" https://Connect.Example.com/ "))
        assertEquals("", GuestName.normalize(""))
        for (bad in listOf("localhost", "a b.com", "x.com;reboot", "-x.com", "x..com", "\$(id).com", "x.com\nEVS_PORT=1")) {
            assertNull(GuestName.normalize(bad), bad)
        }
    }

    @Test
    fun theAdminPageAsksAndShowsHowItWent() = testApplication {
        val dir = Files.createTempDirectory("guestname").toFile()
        val home = File(dir, "home").apply { mkdirs() }
        val data = File(dir, "data")
        val admin = AdminContext(
            auth = AdminAuth(data), apps = Apps(File(dir, "apps"), File(data, "github-token")),
            provisioner = null, settingsFile = File(data, "settings.json"), guestName = GuestName(home, data),
        )
        application { hubModule(Fleet(), dir, StandbyStore(data), admin = admin) }
        val setup = client.post("/admin/api/setup") { setBody("""{"code":"${admin.auth.setupCode()}","password":"correct horse"}""") }
        val cookie = "$ADMIN_COOKIE=" + setup.setCookie().single { it.name == ADMIN_COOKIE }.value

        assertEquals(HttpStatusCode.Unauthorized, client.post("/admin/api/hub/guest-name") { setBody("""{"name":"a.example.com"}""") }.status)
        // An older hub, without hub-rename.sh: says to update first.
        assertTrue(client.post("/admin/api/hub/guest-name") { header(HttpHeaders.Cookie, cookie); setBody("""{"name":"a.example.com"}""") }
            .bodyAsText().contains("update the hub first"))
        File(home, "hub-rename.sh").writeText("")
        assertTrue(client.post("/admin/api/hub/guest-name") { header(HttpHeaders.Cookie, cookie); setBody("""{"name":"bad name"}""") }
            .bodyAsText().contains("isn't a host name"))
        assertFalse(File(data, "guest-name-requested").exists())

        val r = client.post("/admin/api/hub/guest-name") { header(HttpHeaders.Cookie, cookie); setBody("""{"name":"New.Example.com"}""") }
        assertTrue(r.bodyAsText().contains("\"ok\":true"), r.bodyAsText())
        assertEquals("new.example.com\n", File(data, "guest-name-requested").readText())
        assertTrue(client.get("/admin/api/hub/guest-name") { header(HttpHeaders.Cookie, cookie) }.bodyAsText().contains("\"running\":true"))
        assertTrue(client.post("/admin/api/hub/guest-name") { header(HttpHeaders.Cookie, cookie); setBody("""{"name":"b.example.com"}""") }
            .bodyAsText().contains("already running"))
    }

    /** hub-rename.sh itself, with a stand-in hub-cert.sh and systemctl. */
    @Test
    fun theScriptTriesFirstAndPutsTheOldNameBack() {
        val dir = Files.createTempDirectory("rename").toFile()
        val bin = File(dir, "bin").apply { mkdirs() }
        File("../tools/hub-rename.sh").copyTo(File(bin, "hub-rename.sh")).setExecutable(true)
        // Passes or fails as the test says; records what it was asked.
        File(bin, "hub-cert.sh").apply {
            writeText("#!/usr/bin/env bash\necho \"cert \$*\" >> \"$dir/calls\"\nfor a; do [ \"\$a\" = \"\$FAIL_ON\" ] && exit 1; done\nexit 0\n")
            setExecutable(true)
        }
        File(bin, "systemctl").apply { writeText("#!/bin/sh\necho \"systemctl \$*\" >> \"$dir/calls\"\n"); setExecutable(true) }
        val conf = File(dir, "conf").apply { mkdirs() }
        val env = File(conf, "hub.env")
        val data = File(dir, "data").apply { mkdirs() }
        fun run(name: String, failOn: String = "none"): Int {
            File(data, "guest-name-requested").writeText(name + "\n")
            File(dir, "calls").delete()
            return ProcessBuilder("bash", File(bin, "hub-rename.sh").path).apply {
                environment()["EVS_CONF_DIR"] = conf.path
                environment()["EVS_DATA_DIR_ROOT"] = data.path
                environment()["EVS_STATUS_DIR"] = File(dir, "status").path
                environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
                environment()["FAIL_ON"] = failOn
                redirectErrorStream(true)
            }.start().waitFor()
        }
        fun status() = File(dir, "status/guest-name.status").readText().substringBefore(" ")

        env.writeText("EVS_PORT=8080\nEVS_PUBLIC_HOST=old.example.com\nEVS_HTTPS_PORT=443\n")
        assertEquals(0, run("new.example.com"))
        assertEquals("ok", status())
        assertEquals("EVS_PORT=8080\nEVS_PUBLIC_HOST=new.example.com\nEVS_HTTPS_PORT=443\n", env.readText())
        assertEquals("cert --staging --host new.example.com\ncert --force\n", File(dir, "calls").readText())
        assertFalse(File(data, "guest-name-requested").exists())

        // The test run fails (e.g. the DNS key doesn't cover it): nothing changes.
        assertEquals(1, run("other.example.org", failOn = "--staging"))
        assertEquals("failed", status())
        assertTrue(env.readText().contains("EVS_PUBLIC_HOST=new.example.com\n"))
        assertTrue(File(dir, "status/guest-name.log").readText().contains("nothing was changed"))

        // The real one fails: the old name comes back.
        assertEquals(1, run("third.example.com", failOn = "--force"))
        assertTrue(env.readText().contains("EVS_PUBLIC_HOST=new.example.com\n"))
        assertTrue(File(dir, "status/guest-name.log").readText().contains("back to new.example.com"))

        // Something that isn't a host name never reaches hub.env or hub-cert.sh.
        assertEquals(1, run("x.com; rm -rf /"))
        assertFalse(File(dir, "calls").exists())

        // A request that's a link (the hub's user pointing at a root file) is never read.
        val secret = File(dir, "secret").apply { writeText("root:only\n") }
        java.nio.file.Files.createSymbolicLink(File(data, "guest-name-requested").toPath(), secret.toPath())
        File(dir, "calls").delete()
        ProcessBuilder("bash", File(bin, "hub-rename.sh").path).apply {
            environment()["EVS_CONF_DIR"] = conf.path; environment()["EVS_DATA_DIR_ROOT"] = data.path
            environment()["EVS_STATUS_DIR"] = File(dir, "status").path; environment()["PATH"] = bin.path + ":" + System.getenv("PATH")
        }.start().waitFor()
        assertFalse(File(dir, "calls").exists())
        assertFalse(File(dir, "status/guest-name.log").readText().contains("root:only"))
        assertEquals("root:only\n", secret.readText())

        // Empty: guest page off.
        assertEquals(0, run(""))
        assertTrue(env.readText().contains("EVS_PUBLIC_HOST=\n"))
        assertEquals("systemctl restart evs-hub.service\n", File(dir, "calls").readText())
    }
}
