package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleCatchUpTest {
    private class Inbox : Peer {
        val power = mutableListOf<Boolean>()
        override fun send(message: Message) { if (message is Message.Power) power += message.on }
    }

    // 2026-12-10 is a Thursday.
    private var time = LocalDateTime.of(2026, 12, 10, 12, 0)
    private val perimeter = PowerSchedule("zone-perimeter", Target.InZone("perimeter"), onAt = "08:00", offAt = "17:00")

    private fun fleet(): Fleet {
        val f = Fleet(localTime = { time })
        f.handleControl(Message.SetSchedules(listOf(perimeter)))
        return f
    }
    private fun connect(f: Fleet, id: String = "tv1", zone: String? = "perimeter"): Inbox {
        val inbox = Inbox()
        f.tvConnected(TvHello(id, "onn", "1", suggestedName = "P1", suggestedZone = zone), inbox)
        return inbox
    }

    @Test
    fun aBoxOfflineAtTheOffTimeIsTurnedOffWhenItReturns() {
        val f = fleet()
        val first = connect(f)
        assertTrue(first.power.isEmpty(), "nothing has run since the hub started")
        f.tvDisconnected("tv1", first)
        time = time.withHour(17).withMinute(45) // 17:00 off ran without it
        assertEquals(listOf(false), connect(f).power)
    }

    @Test
    fun aBoxOfflineOvernightComesBackOnAfterTheOnTime() {
        val f = fleet()
        val first = connect(f)
        time = time.withHour(16) ; f.tvDisconnected("tv1", first)
        time = time.plusDays(1).withHour(9) // Friday 09:00: 17:00 off and 08:00 on both missed
        assertEquals(listOf(true), connect(f).power)
    }

    @Test
    fun aReconnectWithNoMissedChangeLeavesItAlone() {
        val f = fleet()
        time = time.withHour(18)
        val first = connect(f)
        f.tvDisconnected("tv1", first) // e.g. turned on by hand after hours, then a network blip
        time = time.withHour(18).withMinute(10)
        assertTrue(connect(f).power.isEmpty())
    }

    @Test
    fun otherZonesAndDisabledSchedulesDontApply() {
        val f = fleet()
        time = time.withHour(9)
        val other = connect(f, "tv2", "front_desk"); f.tvDisconnected("tv2", other)
        time = time.withHour(18)
        assertTrue(connect(f, "tv2", "front_desk").power.isEmpty())

        f.handleControl(Message.SetSchedules(listOf(perimeter.copy(enabled = false))))
        time = time.withHour(9)
        val p = connect(f); f.tvDisconnected("tv1", p)
        time = time.withHour(18)
        assertTrue(connect(f).power.isEmpty())
    }

    @Test
    fun aQuietBoxThatRecoversCatchesUpToo() {
        val f = fleet()
        val tv = connect(f)
        f.statusReport("tv1", com.dakotaridge.evs.protocol.PlaybackState())
        f.expireSilent(-1) // went quiet: shown offline, still connected
        time = time.withHour(17).withMinute(5)
        f.statusReport("tv1", com.dakotaridge.evs.protocol.PlaybackState())
        assertEquals(listOf(false), tv.power)
    }

    @Test
    fun lastTransitionLooksBackAcrossTheWeekend() {
        val sat = LocalDateTime.of(2026, 12, 12, 10, 0)
        assertEquals(LocalDateTime.of(2026, 12, 11, 17, 0) to false, PowerScheduler.lastTransition(listOf(perimeter), sat))
        assertEquals(LocalDateTime.of(2026, 12, 10, 8, 0) to true, PowerScheduler.lastTransition(listOf(perimeter), LocalDateTime.of(2026, 12, 10, 8, 0)))
        assertNull(PowerScheduler.lastTransition(listOf(perimeter.copy(enabled = false)), sat))
    }
}
