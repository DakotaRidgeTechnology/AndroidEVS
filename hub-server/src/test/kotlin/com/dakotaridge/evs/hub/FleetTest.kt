package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Zone
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FleetTest {
    /** Records what a peer is sent, apart from the standby screen announced on connect. */
    private class Inbox : Peer {
        val got = mutableListOf<Message>()
        val standby = mutableListOf<Message.Standby>()
        override fun send(message: Message) { if (message is Message.Standby) standby += message else got += message }
    }

    private var now = 100_000L
    private fun fleet(file: File? = null) = Fleet(file, clock = { now }, syncLeadMs = 2_000)

    /** Seven perimeter TVs, one front desk, one conference room, as installed. */
    private fun installed(f: Fleet): Map<String, Inbox> {
        val tvs = (1..9).associate { "tv$it" to Inbox() }
        tvs.forEach { (id, inbox) -> f.tvConnected(TvHello(id, "onn 4K Pro", "1"), inbox) }
        (1..7).forEach { f.handleControl(Message.AssignTv("tv$it", "Perimeter $it", Zone.PERIMETER)) }
        f.handleControl(Message.AssignTv("tv8", "Front desk", Zone.FRONT_DESK))
        f.handleControl(Message.AssignTv("tv9", "Conference room", Zone.CONFERENCE_ROOM))
        return tvs
    }

    @Test
    fun syncedSendToPerimeterSchedulesSameStartOnAllSeven() {
        val f = fleet()
        val tvs = installed(f)
        assertNull(f.handleControl(Message.SendContent(Target.InZone(Zone.PERIMETER), MediaSource.HubFile("reel.mp4"), loop = true)))

        val plays = (1..7).map { tvs.getValue("tv$it").got.single() }.map { assertIs<Message.Play>(it) }
        assertTrue(plays.all { it.startAtHubMs == now + 2_000 && it.loop })
        assertTrue(tvs.getValue("tv8").got.isEmpty())
        assertTrue(tvs.getValue("tv9").got.isEmpty())
    }

    @Test
    fun moveContentContinuesFromCurrentPosition() {
        val f = fleet()
        val tvs = installed(f)
        val source = MediaSource.StreamUrl("http://x/a.mp4")
        f.statusReport("tv9", PlaybackState(source, playing = true, positionMs = 30_000, atHubMs = now - 5_000))

        assertNull(f.handleControl(Message.MoveContent("tv9", Target.Tv("tv8"), stopSource = true)))

        val play = assertIs<Message.Play>(tvs.getValue("tv8").got.single())
        assertEquals(source, play.source)
        // 30 s at report time + 5 s since + 2 s scheduling lead.
        assertEquals(37_000, play.startPositionMs)
        assertEquals(Message.StopPlayback, tvs.getValue("tv9").got.single())
    }

    @Test
    fun offlineTvsAreSkippedAndReported() {
        val f = fleet()
        val tvs = installed(f)
        f.tvDisconnected("tv8", tvs.getValue("tv8"))
        val err = f.handleControl(Message.SendContent(Target.InZone(Zone.FRONT_DESK), MediaSource.HubFile("a.mp4")))
        assertNotNull(err)
        assertTrue(tvs.getValue("tv8").got.isEmpty())
    }

    @Test
    fun assignmentsSurviveRestart() {
        val file = File(Files.createTempDirectory("evs").toFile(), "assign.json")
        installed(fleet(file))
        val restarted = fleet(file)
        val perimeter = restarted.snapshot().filter { it.zone == Zone.PERIMETER }
        assertEquals(7, perimeter.size)
        assertTrue(perimeter.none { it.online })
        assertEquals(listOf("tv1", "tv2", "tv3", "tv4", "tv5", "tv6", "tv7"), restarted.resolve(Target.InZone(Zone.PERIMETER)).sorted())
    }

    @Test
    fun controllersGetFleetUpdates() {
        val f = fleet()
        val tablet = Inbox()
        f.controllerConnected(tablet)
        installed(f)
        val last = assertIs<Message.Fleet>(tablet.got.last())
        assertEquals(9, last.tvs.size)
        assertEquals(Zone.CONFERENCE_ROOM, last.tvs.first().zone)
    }

    @Test
    fun standbyIsAnnouncedOnConnectAndOnChange() {
        val f = fleet()
        val tvs = installed(f)
        assertTrue(tvs.values.all { it.standby.single().info == null })
        val logo = com.dakotaridge.evs.protocol.StandbyInfo("abc", com.dakotaridge.evs.protocol.StandbyInfo.Kind.IMAGE, "image/png", 10, "logo.png")
        f.standby = logo
        assertTrue(tvs.values.all { it.standby.last().info == logo })
        val late = Inbox()
        f.tvConnected(TvHello("tv10", "sim", "1"), late)
        assertEquals(logo, late.standby.single().info)
    }

    @Test
    fun powerOffPerimeterReachesOnlyThoseSeven() {
        val f = fleet()
        val tvs = installed(f)
        assertNull(f.handleControl(Message.SetPower(Target.InZone(Zone.PERIMETER), on = false)))
        (1..7).forEach { assertEquals(Message.Power(false), tvs.getValue("tv$it").got.single()) }
        assertTrue(tvs.getValue("tv8").got.isEmpty() && tvs.getValue("tv9").got.isEmpty())
    }

    @Test
    fun schedulesAreValidatedPersistedAndSentToControllers() {
        val dir = Files.createTempDirectory("evs").toFile()
        val f = fleet(File(dir, "tv-assignments.json"))
        val tablet = Inbox()
        f.controllerConnected(tablet)
        assertEquals(Message.Schedules(emptyList()), tablet.got.last())

        val bad = com.dakotaridge.evs.protocol.PowerSchedule("p", Target.All, "7:30am", "18:30")
        assertNotNull(f.handleControl(Message.SetSchedules(listOf(bad))))

        val good = bad.copy(onAt = "07:30")
        assertNull(f.handleControl(Message.SetSchedules(listOf(good))))
        assertEquals(Message.Schedules(listOf(good)), tablet.got.last())
        assertEquals(listOf(good), fleet(File(dir, "tv-assignments.json")).schedules, "survives a hub restart")
    }
}
