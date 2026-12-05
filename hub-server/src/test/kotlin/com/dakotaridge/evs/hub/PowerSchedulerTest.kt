package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.Zones
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PowerSchedulerTest {
    private val perimeter = PowerSchedule("perim", Target.InZone(Zones.PERIMETER), onAt = "07:30", offAt = "18:30")
    // 2026-12-07 is a Monday; 2026-12-12 a Saturday.
    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m)

    @Test
    fun firesOnceAtEachTransition() {
        val s = PowerScheduler()
        assertTrue(s.due(listOf(perimeter), at(7, 7, 29)).isEmpty())
        assertEquals(listOf(true), s.due(listOf(perimeter), at(7, 7, 30)).map { it.on })
        assertTrue(s.due(listOf(perimeter), at(7, 7, 31)).isEmpty(), "only once")
        assertEquals(listOf(false), s.due(listOf(perimeter), at(7, 18, 30)).map { it.on })
        assertEquals(listOf(true), s.due(listOf(perimeter), at(8, 7, 30)).map { it.on }, "again next day")
    }

    @Test
    fun catchesUpAfterHubRestartButNotHoursLater() {
        assertEquals(1, PowerScheduler().due(listOf(perimeter), at(7, 7, 45)).size)
        assertTrue(PowerScheduler().due(listOf(perimeter), at(7, 12, 0)).isEmpty())
    }

    @Test
    fun respectsDaysAndEnabled() {
        assertTrue(PowerScheduler().due(listOf(perimeter), at(12, 7, 30)).isEmpty(), "weekend")
        assertTrue(PowerScheduler().due(listOf(perimeter.copy(enabled = false)), at(7, 7, 30)).isEmpty())
        assertEquals(1, PowerScheduler().due(listOf(perimeter.copy(days = setOf(6))), at(12, 7, 30)).size)
    }
}
