package com.dakotaridge.evs.hub

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HubUpdateTest {
    private fun installedHub(): Pair<File, File> {
        val home = Files.createTempDirectory("hub-home").toFile()
        File(home, "COMMIT").writeText("abc123\n"); File(home, "BRANCH").writeText("main\n")
        File(home, "hub-update.sh").writeText("#!/bin/sh\n")
        return home to Files.createTempDirectory("hub-data").toFile()
    }

    @Test
    fun checkListsWhatIsNewOnTheBranch() = runBlocking {
        var asked = ""
        val gh = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                asked = ex.requestURI.path
                val body = """{"status":"ahead","ahead_by":2,"commits":[
                  {"commit":{"message":"Older change\n\ndetails"}},{"commit":{"message":"Newest change"}}]}""".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            val (home, data) = installedHub()
            val s = HubUpdate(home, data, token = { null }, repo = "o/r", api = "http://127.0.0.1:${gh.address.port}").check()
            assertEquals("/repos/o/r/compare/abc123...main", asked)
            assertNull(s.error); assertEquals(2, s.behind)
            assertEquals(listOf("Newest change", "Older change"), s.changes)
        } finally { gh.stop(0) }
    }

    @Test
    fun requestAsksSystemdOnceAndShowsProgress() {
        val (home, data) = installedHub()
        val u = HubUpdate(home, data, token = { null })
        assertTrue(u.status().available); assertFalse(u.status().running)
        assertNull(u.request())
        assertTrue(File(data, "hub-update-requested").exists())
        assertTrue(u.status().running)
        assertNotNull(u.request()) // already running
        // hub-update.sh takes the request, works, finishes:
        File(data, "hub-update-requested").delete()
        File(data, "hub-update.status").writeText("running ${System.currentTimeMillis() / 1000}\n")
        assertTrue(u.status().running)
        File(data, "hub-update.status").writeText("ok ${System.currentTimeMillis() / 1000}\n")
        File(data, "hub-update.log").writeText("== done\n")
        val s = u.status()
        assertFalse(s.running); assertEquals("ok", s.last); assertEquals("== done", s.log)
    }

    @Test
    fun withoutTheUpdaterItSaysHowToGetIt() {
        val home = Files.createTempDirectory("hub-home").toFile()
        val u = HubUpdate(home, Files.createTempDirectory("hub-data").toFile(), token = { null })
        assertFalse(u.status().available)
        assertNotNull(u.request())
    }

    @Test
    fun adminSignInSurvivesAHubRestart() {
        val dir = Files.createTempDirectory("auth").toFile()
        val a = AdminAuth(dir)
        val s = (a.setPassword("correct horse", a.setupCode()) as AdminAuth.Result.Ok).session
        val again = AdminAuth(dir) // the hub restarted
        assertTrue(again.isValid(s))
        assertFalse(File(dir, "admin-sessions.json").readText().contains(s)) // only a hash is kept
        again.logout(s)
        assertFalse(AdminAuth(dir).isValid(s))
    }

    @Test
    fun aFailureFromBeforeThisInstallIsntShown() {
        val (home, data) = installedHub()
        val now = System.currentTimeMillis()
        File(home, "COMMIT").setLastModified(now)                                       // installed now...
        File(data, "hub-update.status").writeText("failed ${(now - 3_600_000) / 1000}\n") // ...after an hour-old failure
        File(data, "hub-update.log").writeText("sudo: user 'avhub' not found\n")
        val s = HubUpdate(home, data, token = { null }).status()
        assertNull(s.last); assertNull(s.log)
        File(data, "hub-update.status").writeText("failed ${(now + 5_000) / 1000}\n")    // a newer failure is shown
        assertEquals("failed", HubUpdate(home, data, token = { null }).status().last)
    }
}
