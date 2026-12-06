package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.ZoneInfo
import com.dakotaridge.evs.protocol.Zones
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FleetTest {
    /** Records what a peer is sent, apart from the standby screen and its own name. */
    private class Inbox : Peer {
        val got = mutableListOf<Message>()
        val standby = mutableListOf<Message.Standby>()
        val placement = mutableListOf<Message.Placement>()
        override fun send(message: Message) {
            when (message) {
                is Message.Standby -> standby += message
                is Message.Placement -> placement += message
                is Message.GuestInfo, is Message.Theme -> {}
                else -> got += message
            }
        }
    }

    private var now = 100_000L
    private fun fleet(file: File? = null) = Fleet(file, clock = { now }, syncLeadMs = 2_000)

    /** Seven perimeter TVs, one front desk, one conference room, as installed. */
    private fun installed(f: Fleet): Map<String, Inbox> {
        val tvs = (1..9).associate { "tv$it" to Inbox() }
        tvs.forEach { (id, inbox) -> f.tvConnected(TvHello(id, "onn 4K Pro", "1"), inbox) }
        (1..7).forEach { f.handleControl(Message.AssignTv("tv$it", "Perimeter $it", Zones.PERIMETER)) }
        f.handleControl(Message.AssignTv("tv8", "Front desk", Zones.FRONT_DESK))
        f.handleControl(Message.AssignTv("tv9", "Conference room", Zones.CONFERENCE_ROOM))
        return tvs
    }

    @Test
    fun syncedSendToPerimeterSchedulesSameStartOnAllSeven() {
        val f = fleet()
        val tvs = installed(f)
        assertNull(f.handleControl(Message.SendContent(Target.InZone(Zones.PERIMETER), MediaSource.HubFile("reel.mp4"), loop = true)))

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
        val err = f.handleControl(Message.SendContent(Target.InZone(Zones.FRONT_DESK), MediaSource.HubFile("a.mp4")))
        assertNotNull(err)
        assertTrue(tvs.getValue("tv8").got.isEmpty())
    }

    @Test
    fun assignmentsSurviveRestart() {
        val file = File(Files.createTempDirectory("evs").toFile(), "assign.json")
        installed(fleet(file))
        val restarted = fleet(file)
        val perimeter = restarted.snapshot().filter { it.zone == Zones.PERIMETER }
        assertEquals(7, perimeter.size)
        assertTrue(perimeter.none { it.online })
        assertEquals(listOf("tv1", "tv2", "tv3", "tv4", "tv5", "tv6", "tv7"), restarted.resolve(Target.InZone(Zones.PERIMETER)).sorted())
    }

    @Test
    fun controllersGetFleetUpdates() {
        val f = fleet()
        val tablet = Inbox()
        f.controllerConnected(tablet)
        installed(f)
        val last = assertIs<Message.Fleet>(tablet.got.last())
        assertEquals(9, last.tvs.size)
        assertEquals(Zones.PERIMETER, last.tvs.first().zone, "zones in their listed order")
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
        assertNull(f.handleControl(Message.SetPower(Target.InZone(Zones.PERIMETER), on = false)))
        (1..7).forEach { assertEquals(Message.Power(false), tvs.getValue("tv$it").got.single()) }
        assertTrue(tvs.getValue("tv8").got.isEmpty() && tvs.getValue("tv9").got.isEmpty())
    }

    @Test
    fun schedulesAreValidatedPersistedAndSentToControllers() {
        val dir = Files.createTempDirectory("evs").toFile()
        val f = fleet(File(dir, "tv-assignments.json"))
        val tablet = Inbox()
        f.controllerConnected(tablet)
        assertEquals(Message.Schedules(emptyList()), tablet.got.filterIsInstance<Message.Schedules>().last())

        val bad = com.dakotaridge.evs.protocol.PowerSchedule("p", Target.All, "7:30am", "18:30")
        assertNotNull(f.handleControl(Message.SetSchedules(listOf(bad))))

        val good = bad.copy(onAt = "07:30")
        assertNull(f.handleControl(Message.SetSchedules(listOf(good))))
        assertEquals(Message.Schedules(listOf(good)), tablet.got.last())
        assertEquals(listOf(good), fleet(File(dir, "tv-assignments.json")).schedules, "survives a hub restart")
    }

    private fun Fleet.names(zone: String?) = snapshot().filter { it.zone == zone }.map { it.name }

    @Test
    fun rearrangeTvsWithinAndAcrossZones() {
        val f = fleet()
        installed(f)
        assertEquals((1..7).map { "Perimeter $it" }, f.names(Zones.PERIMETER), "assigned in order")

        // Swap 1 and 2, and move 7 to the front desk.
        assertNull(f.handleControl(Message.ArrangeZone(Zones.PERIMETER, listOf("tv2", "tv1", "tv3", "tv4", "tv5", "tv6"))))
        assertNull(f.handleControl(Message.ArrangeZone(Zones.FRONT_DESK, listOf("tv8", "tv7"))))
        assertEquals(listOf(2, 1, 3, 4, 5, 6).map { "Perimeter $it" }, f.names(Zones.PERIMETER))
        assertEquals(listOf("Front desk", "Perimeter 7"), f.names(Zones.FRONT_DESK))

        assertNotNull(f.handleControl(Message.ArrangeZone("nowhere", listOf("tv1"))))
        assertNotNull(f.handleControl(Message.ArrangeZone(Zones.PERIMETER, listOf("tv1", "tv1"))))
        assertNotNull(f.handleControl(Message.AssignTv("tv1", "  ", Zones.PERIMETER)), "blank name")
    }

    @Test
    fun addRenameReorderAndDeleteZones() {
        val dir = Files.createTempDirectory("evs").toFile()
        val f = fleet(File(dir, "tv-assignments.json"))
        val tvs = installed(f)
        val tablet = Inbox()
        f.controllerConnected(tablet)
        f.handleControl(Message.SetSchedules(listOf(
            com.dakotaridge.evs.protocol.PowerSchedule("fd", Target.InZone(Zones.FRONT_DESK), "07:00", "19:00"),
        )))

        // Add a "Break room" zone first, rename Perimeter, delete Front desk.
        val zones = listOf(
            ZoneInfo(Zones.newId("Break room", f.zones.map { it.id }), "Break room"),
            ZoneInfo(Zones.PERIMETER, "Showroom"),
            ZoneInfo(Zones.CONFERENCE_ROOM, "Conference room"),
        )
        assertNull(f.handleControl(Message.SaveZones(zones)))
        assertEquals("break_room", zones[0].id)
        assertEquals(Message.Zones(zones), tablet.got.filterIsInstance<Message.Zones>().last())
        assertNull(f.snapshot().single { it.tvId == "tv8" }.zone, "front desk TV now unassigned")
        assertTrue(f.schedules.isEmpty(), "deleted zone's schedule dropped")
        assertEquals("tv1", f.snapshot().first().tvId, "zone order follows the list")

        // A new zone works as a target right away.
        assertNull(f.handleControl(Message.AssignTv("tv8", "Coffee bar", "break_room")))
        f.handleControl(Message.SendContent(Target.InZone("break_room"), MediaSource.HubFile("menu.mp4")))
        assertIs<Message.Play>(tvs.getValue("tv8").got.last())

        assertNotNull(f.handleControl(Message.SaveZones(zones + ZoneInfo("x", "showroom"))), "duplicate name")
        assertNotNull(f.handleControl(Message.SaveZones(listOf(ZoneInfo("x", " ")))), "blank name")

        val restarted = fleet(File(dir, "tv-assignments.json"))
        assertEquals(zones, restarted.zones)
        assertEquals("break_room", restarted.snapshot().single { it.tvId == "tv8" }.zone)
    }

    @Test
    fun forgetTvRemovesOfflineAndResetsOnline() {
        val f = fleet()
        val tvs = installed(f)
        f.tvDisconnected("tv9", tvs.getValue("tv9"))
        assertNull(f.handleControl(Message.ForgetTv("tv9")))
        assertTrue(f.snapshot().none { it.tvId == "tv9" })

        assertNull(f.handleControl(Message.ForgetTv("tv8")))
        val tv8 = f.snapshot().single { it.tvId == "tv8" }
        assertNull(tv8.zone); assertEquals("New TV tv8", tv8.name)
    }

    @Test
    fun provisionedBoxSetsItselfUpOnce() {
        val f = fleet()
        installed(f)
        f.tvConnected(TvHello("box10", "onn 4K Pro", "1", suggestedName = "Perimeter 8", suggestedZone = "Perimeter"), Inbox())
        val tv = f.snapshot().single { it.tvId == "box10" }
        assertEquals("Perimeter 8", tv.name); assertEquals(Zones.PERIMETER, tv.zone)
        assertEquals("Perimeter 8", f.names(Zones.PERIMETER).last(), "added at the end")

        // Renamed on the tablet later: the box's suggestion no longer applies.
        f.handleControl(Message.AssignTv("box10", "Entrance", Zones.PERIMETER))
        f.tvConnected(TvHello("box10", "onn 4K Pro", "1", suggestedName = "Perimeter 8", suggestedZone = Zones.PERIMETER), Inbox())
        assertEquals("Entrance", f.snapshot().single { it.tvId == "box10" }.name)
    }

    @Test
    fun provisioningIntoANewZoneCreatesIt() {
        val f = fleet()
        installed(f)
        val tablet = Inbox()
        f.controllerConnected(tablet)
        f.tvConnected(TvHello("box11", "onn 4K Pro", "1", suggestedName = "Coffee bar", suggestedZone = "Break room"), Inbox())
        val zone = f.zones.last()
        assertEquals("Break room", zone.name); assertEquals("break_room", zone.id)
        assertEquals("break_room", f.snapshot().single { it.tvId == "box11" }.zone)
        assertEquals(Message.Zones(f.zones), tablet.got.filterIsInstance<Message.Zones>().last(), "tablet told")

        // A second box naming the same zone (by id, or a different case) joins it.
        f.tvConnected(TvHello("box12", "onn 4K Pro", "1", suggestedName = "Kitchen", suggestedZone = "break_room"), Inbox())
        f.tvConnected(TvHello("box13", "onn 4K Pro", "1", suggestedName = "Fridge", suggestedZone = "BREAK ROOM"), Inbox())
        assertEquals(1, f.zones.count { it.name == "Break room" })
        assertEquals(listOf("Coffee bar", "Kitchen", "Fridge"), f.names("break_room"))

        // An id-style name gets a readable name.
        f.tvConnected(TvHello("box14", "onn 4K Pro", "1", suggestedName = "Lobby", suggestedZone = "west_wing"), Inbox())
        assertEquals("West wing", f.zones.last().name)
    }

    @Test
    fun identifyShowsNameOnThatTv() {
        val f = fleet()
        val tvs = installed(f)
        assertNull(f.handleControl(Message.Identify("tv3")))
        assertEquals(Message.ShowIdentity("Perimeter 3", "Perimeter"), tvs.getValue("tv3").got.last())
    }

    @Test
    fun namesSortNaturallyBeforeAnyArranging() {
        assertEquals(listOf("Perimeter 2", "Perimeter 10", "perimeter 11"),
            listOf("Perimeter 10", "perimeter 11", "Perimeter 2").sortedWith(naturalOrder))
    }

    @Test
    fun eachTvIsToldItsNameOnceAndAgainWhenRenamed() {
        val f = fleet()
        val tvs = installed(f)
        val tv1 = tvs.getValue("tv1")
        assertEquals(Message.Placement("Perimeter 1", "Perimeter"), tv1.placement.last())
        val before = tv1.placement.size
        f.handleControl(Message.AssignTv("tv8", "Lobby desk", Zones.FRONT_DESK))
        assertEquals(before, tv1.placement.size)   // others' changes aren't repeated to it
        assertEquals("Lobby desk", tvs.getValue("tv8").placement.last().name)
    }
}
