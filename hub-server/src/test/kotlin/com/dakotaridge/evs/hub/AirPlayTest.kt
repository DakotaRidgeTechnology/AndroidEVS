package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zones
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AirPlayTest {
    @Test
    fun oneReceiverPerGuestZoneWithTheScreenCode() {
        val a = AirPlay()
        val specs = a.specs(listOf("perimeter" to "Perimeter", "conference_room" to "Conference room"), "4821")
        assertEquals(listOf(7000, 7010), specs.map { it.port })
        val cmd = a.command(specs[1])
        assertEquals("Conference room", cmd[cmd.indexOf("-n") + 1])
        assertEquals("4821", cmd[cmd.indexOf("-pin") + 1])
        assertEquals(AirPlay.macFor("conference_room", "4821"), cmd[cmd.indexOf("-m") + 1])
        assertTrue(Regex("02(:[0-9a-f]{2}){5}").matches(AirPlay.macFor("x", "1234")))
        assertTrue(AirPlay.macFor("x", "1234") != AirPlay.macFor("x", "5678"), "a new code: a new receiver to the phones")
        val sink = cmd[cmd.indexOf("-vs") + 1]
        assertTrue("rtsp://127.0.0.1:8554/airplay-conference_room" in sink, sink)
        assertTrue(sink.startsWith("identity !"), "UxPlay puts name= after the first word")
        assertTrue(sink.endsWith("! fakesink"), "and sync= after the last, which must be a real sink")
        assertEquals("no", cmd[cmd.indexOf("-vsync") + 1], "frames not held back for the sound's timing")
        assertTrue("intervideosrc channel=airplay-conference_room timeout=86400000000000 ! video/x-raw,framerate=30/1" in sink, "re-timed: UxPlay's frames have no timestamps")
    }

    @Test
    fun eachReceiverKeepsItsKeyAndPairedPhonesAcrossRestarts() {
        val dir = Files.createTempDirectory("keys").toFile()
        val a = AirPlay(keyDir = dir)
        val cmd = a.command(a.specs(listOf("perimeter" to "Perimeter"), "4821").single())
        assertEquals(File(dir, "airplay-perimeter.pem").path, cmd[cmd.indexOf("-key") + 1])
        assertEquals(File(dir, "airplay-perimeter.register").path, cmd[cmd.indexOf("-reg") + 1])
        assertEquals(cmd[cmd.indexOf("-key") + 1], a.command(a.specs(listOf("perimeter" to "Perimeter"), "1111").single()).let { it[it.indexOf("-key") + 1] })
    }

    @Test
    fun thePhonesSoundGoesToItsOwnRelayPathAndOnToTheScreens() {
        val spec = AirPlay().specs(listOf("perimeter" to "Perimeter"), "4821").single()
        val cmd = AirPlay().command(spec)
        assertTrue("-a" !in cmd)
        val sink = cmd[cmd.indexOf("-as") + 1]
        assertTrue("rtsp://127.0.0.1:8554/airplay-perimeter-sound" in sink, sink)
        assertTrue("opusenc" in sink && sink.endsWith("! fakesink"), sink)
        val source = AirPlayShows.sourceFor(spec)
        assertEquals("airplay-perimeter-sound", source.soundPath)

        val quiet = AirPlay(sound = false).specs(listOf("perimeter" to "Perimeter"), "4821").single()
        assertTrue("-a" in AirPlay(sound = false).command(quiet))
        assertTrue("-as" !in AirPlay(sound = false).command(quiet))
        assertEquals(null, AirPlayShows.sourceFor(quiet).soundPath)
    }

    @Test
    fun receiversRestartWhenTheCodeChangesAndStopWhenAZoneCloses() {
        val dir = Files.createTempDirectory("ap").toFile()
        val log = File(dir, "started")
        val fake = File(dir, "uxplay").apply {
            writeText("#!/bin/sh\necho \"$2 $5\" >> '${log.path}'\nexec sleep 60\n"); setExecutable(true)
        }
        val a = AirPlay(binary = fake.path)
        try {
            // Each step waits until the fake receivers have really started (processes start
            // asynchronously; one stopped before it ran wouldn't have logged itself).
            fun started(n: Int) {
                val until = System.currentTimeMillis() + 10_000
                while ((if (log.exists()) log.readLines().size else 0) < n && System.currentTimeMillis() < until) Thread.sleep(20)
            }
            a.apply(a.specs(listOf("perimeter" to "Perimeter", "conference_room" to "Conference room"), "1111"))
            started(2)
            a.apply(a.specs(listOf("perimeter" to "Perimeter", "conference_room" to "Conference room"), "1111")) // no change
            a.apply(a.specs(listOf("perimeter" to "Perimeter"), "2222"))
            started(3)
            Thread.sleep(300) // nothing more should start
            assertEquals(setOf("Perimeter 1111", "Conference room 1111"), log.readLines().take(2).toSet())
            assertEquals(listOf("Perimeter 2222"), log.readLines().drop(2))
            assertEquals(listOf("perimeter"), a.active().map { it.zoneId })
        } finally {
            a.stopAll()
        }
        assertTrue(a.active().isEmpty())
    }

    @Test
    fun aPhoneCountsOnlyWhileConnectedToTheReceiver() {
        val dir = Files.createTempDirectory("net").toFile()
        val head = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
        val spec = AirPlay().specs(listOf("perimeter" to "Perimeter"), "1234")[0]   // port 7000 = 1B58
        fun tcp(vararg rows: String) = File(dir, "tcp").writeText(head + rows.joinToString("\n") + "\n")
        val listen = "   0: 00000000:1B58 00000000:0000 0A 00000000:00000000 00:00000000 00000000   999        0 1 1"
        val phone = "   1: 0A0000AC:1B59 6E00000A:C350 01 00000000:00000000 00:00000000 00000000   999        0 2 1"
        val local = "   2: 0100007F:1B58 0100007F:D000 01 00000000:00000000 00:00000000 00000000   999        0 3 1"
        val other = "   3: 0A0000AC:22B8 6E00000A:C350 01 00000000:00000000 00:00000000 00000000   999        0 4 1"
        tcp(listen, phone)
        assertTrue(AirPlay().hasClient(spec, dir), "phone connected to the receiver's port + 1")
        tcp(listen, local, other)
        assertTrue(!AirPlay().hasClient(spec, dir), "listening, loopback and other ports don't count")
    }

    private class Tv : Peer {
        val got = mutableListOf<Message>()
        override fun send(message: Message) { got += message }
    }

    @Test
    fun mirroringTakesTheZoneAndGivesItBack() = runBlocking {
        val fleet = Fleet()
        val tv = Tv()
        fleet.tvConnected(TvHello("p1", "onn", "1"), tv)
        fleet.handleControl(Message.AssignTv("p1", "Perimeter 1", Zones.PERIMETER))
        var live = false
        val shows = AirPlayShows(fleet, { live })
        val spec = AirPlay().specs(listOf("perimeter" to "Perimeter"), "1234")

        shows.check(spec, now = 0)
        assertTrue(tv.got.none { it is Message.Play })
        live = true
        shows.check(spec, now = 1_000)
        val src = assertIs<MediaSource.LiveStream>(tv.got.filterIsInstance<Message.Play>().single().source)
        assertEquals("airplay-perimeter", src.path)
        fleet.statusReport("p1", PlaybackState(src, playing = true))

        live = false
        shows.check(spec, now = 2_000)
        shows.check(spec, now = 4_000)                     // brief drop: still on
        assertTrue(tv.got.last() !is Message.StopPlayback)
        shows.check(spec, now = 6_500)
        assertIs<Message.StopPlayback>(tv.got.last())
    }

    @Test
    fun aLiveSyncSettingOtherThanTheDefaultIsSentAsAScreenConnects() {
        val fleet = Fleet()
        val a = Tv(); fleet.tvConnected(TvHello("a", "onn", "1"), a)
        assertTrue(a.got.none { it is Message.LiveSync }, "default: nothing to say")
        fleet.liveSyncMs = 0
        val b = Tv(); fleet.tvConnected(TvHello("b", "onn", "1"), b)
        assertEquals(Message.LiveSync(0), b.got.filterIsInstance<Message.LiveSync>().single())
    }

    @Test
    fun screensSayAirPlayOnlyWhereGuestsMayShare() {
        val fleet = Fleet()
        val p = Tv(); val d = Tv()
        fleet.tvConnected(TvHello("p1", "onn", "1"), p); fleet.tvConnected(TvHello("d1", "onn", "1"), d)
        fleet.handleControl(Message.AssignTv("p1", "Perimeter 1", Zones.PERIMETER))
        fleet.handleControl(Message.AssignTv("d1", "Desk", Zones.FRONT_DESK))
        fleet.setGuestAccess(null, "5555", airplay = true)
        assertEquals(Message.GuestInfo(null, "5555", "Perimeter"), p.got.filterIsInstance<Message.GuestInfo>().last())
        assertEquals(Message.GuestInfo(null, null, null), d.got.filterIsInstance<Message.GuestInfo>().last())
    }
}
