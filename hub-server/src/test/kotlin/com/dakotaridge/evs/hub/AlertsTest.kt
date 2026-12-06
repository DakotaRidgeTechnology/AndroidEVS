package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlertsTest {
    private val now = LocalDateTime.of(2026, 12, 7, 10, 0) // a Monday
    private val t0 = 1_000_000_000L
    private val min = 60_000L
    private fun tv(id: String, online: Boolean, displayOn: Boolean = true) =
        TvStatus(id, "Screen $id", "perimeter", online, playback = PlaybackState(displayOn = displayOn))

    @Test
    fun aScreenOfflineIsReportedOnceAndAgainWhenBack() {
        val w = HealthWatch(); val s = AlertSettings(offlineMinutes = 3)
        fun check(at: Long, vararg screens: HealthWatch.Screen) = w.check(s, at, now, screens.toList(), null, null)
        assertTrue(check(t0 + 2 * min, HealthWatch.Screen(tv("1", false), t0, false)).isEmpty(), "not yet: 2 minutes")
        val down = check(t0 + 3 * min, HealthWatch.Screen(tv("1", false), t0, false), HealthWatch.Screen(tv("2", false), t0, false))
        assertEquals(2, down.size); assertTrue(down[0].startsWith("Screen 1 is offline"))
        assertTrue(check(t0 + 10 * min, HealthWatch.Screen(tv("1", false), t0, false)).isEmpty(), "said once")
        assertEquals(listOf("Screen 1 is back online."), check(t0 + 11 * min, HealthWatch.Screen(tv("1", true), t0 + 11 * min, false)))
        // Turned off on purpose, or asleep on schedule: nothing.
        assertTrue(check(t0 + 30 * min, HealthWatch.Screen(tv("3", false, displayOn = false), t0, true)).isEmpty())
    }

    @Test
    fun diskAndCertificate() {
        val w = HealthWatch(); val s = AlertSettings()
        val gb = 1024L * 1024 * 1024
        assertEquals(1, w.check(s, t0, now, emptyList(), 3 * gb, null).size)
        assertTrue(w.check(s, t0, now, emptyList(), 2 * gb, null).isEmpty(), "said once")
        assertTrue(w.check(s, t0, now, emptyList(), 10 * gb, null).isEmpty())
        assertEquals(1, w.check(s, t0, now, emptyList(), 3 * gb, null).size, "again after it recovered")
        val cert = w.check(s, t0, now, emptyList(), null, t0 + 5 * 86_400_000L)
        assertTrue(cert.single().contains("5 days"))
        assertTrue(w.check(s, t0, now.plusHours(2), emptyList(), null, t0 + 5 * 86_400_000L).isEmpty(), "once a day")
        assertTrue(w.check(s, t0, now, emptyList(), null, t0 + 40 * 86_400_000L).isEmpty())
    }

    @Test
    fun offHoursFollowTheZonesSchedule() {
        val sched = listOf(PowerSchedule("a", Target.InZone("perimeter"), "08:00", "18:00"))
        assertFalse(HealthWatch.scheduledOff(sched, "perimeter", now))
        assertTrue(HealthWatch.scheduledOff(sched, "perimeter", now.withHour(20)))
        assertTrue(HealthWatch.scheduledOff(sched, "perimeter", LocalDateTime.of(2026, 12, 12, 10, 0)), "Saturday")
        assertFalse(HealthWatch.scheduledOff(sched, "front-desk", now.withHour(20)), "no schedule: always watched")
    }

    @Test
    fun webhookGetsOneMessageAndSettingsKeepThePassword() {
        val got = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/hook") { ex -> got += ex.requestBody.readBytes().decodeToString(); ex.sendResponseHeaders(204, -1); ex.close() }
            start()
        }
        try {
            val file = Files.createTempDirectory("a").resolve("alerts.json").toFile()
            val a = Alerts(file)
            a.save(AlertSettings(webhookUrl = "http://127.0.0.1:${server.address.port}/hook", smtpPassword = "pw"))
            assertEquals("web hook: sent", a.send(listOf("Screen 1 is offline.", "Screen 2 is offline.")))
            assertEquals(1, got.size)
            assertTrue(got[0].contains("2 things need a look") && got[0].contains("Screen 2"))
            // Saving from the page (password left blank) keeps the saved one.
            a.save(a.settings.copy(smtpPassword = "", offlineMinutes = 5))
            assertEquals("pw", Alerts(file).settings.smtpPassword)
            assertEquals(5, Alerts(file).settings.offlineMinutes)
            assertEquals(2, a.recent().size)
        } finally { server.stop(0) }
    }
}
