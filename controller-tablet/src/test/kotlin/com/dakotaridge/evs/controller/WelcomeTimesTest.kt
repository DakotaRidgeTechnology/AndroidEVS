package com.dakotaridge.evs.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class WelcomeTimesTest {
    @Test fun timesAsPeopleTypeThem() {
        assertEquals(LocalTime.of(14, 30), parseClock("2:30 pm"))
        assertEquals(LocalTime.of(14, 0), parseClock("2pm"))
        assertEquals(LocalTime.of(14, 0), parseClock("2"))       // a bare 1-6: afternoon
        assertEquals(LocalTime.of(9, 0), parseClock("9"))
        assertEquals(LocalTime.of(9, 30), parseClock("930"))
        assertEquals(LocalTime.of(14, 30), parseClock("14:30"))
        assertEquals(LocalTime.of(0, 15), parseClock("12:15 a.m."))
        assertEquals(LocalTime.of(12, 0), parseClock("12 pm"))
        assertNull(parseClock("25:00"))
        assertNull(parseClock("2:75"))
        assertNull(parseClock("soon"))
        assertNull(parseClock("13pm"))
    }

    @Test fun laterTodayOrTomorrow() {
        val zone = ZoneId.of("America/Denver")
        val now = LocalDateTime.of(2026, 12, 7, 15, 0).atZone(zone).toInstant().toEpochMilli()
        val at4 = nextAt(LocalTime.of(16, 0), now, zone)
        assertEquals(3_600_000L, at4 - now)
        assertEquals("today 4:00 pm", dayAndClock(at4, now, zone))
        val at9 = nextAt(LocalTime.of(9, 0), now, zone)
        assertEquals("tomorrow 9:00 am", dayAndClock(at9, now, zone))
    }
}
