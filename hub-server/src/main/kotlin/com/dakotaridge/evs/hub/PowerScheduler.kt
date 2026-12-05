package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.PowerSchedule
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Decides when schedules fire. Pure: [due] is given the time, so tests control the clock.
 * An event fires once per day, at its time or within [catchUp] after it, so a hub that was
 * restarting at 07:30 still turns the displays on at 07:34.
 */
class PowerScheduler(private val catchUp: Duration = Duration.ofMinutes(30)) {
    data class Event(val schedule: PowerSchedule, val on: Boolean)

    private val fired = HashSet<Triple<String, Boolean, LocalDate>>()

    fun due(schedules: List<PowerSchedule>, now: LocalDateTime): List<Event> {
        val today = now.toLocalDate()
        fired.removeIf { it.third.isBefore(today.minusDays(1)) }
        return schedules.filter { it.enabled && now.dayOfWeek.value in it.days }.flatMap { s ->
            listOfNotNull(
                parse(s.onAt)?.let { s to (true to it) },
                parse(s.offAt)?.let { s to (false to it) },
            )
        }.mapNotNull { (s, ev) ->
            val (on, at) = ev
            val start = today.atTime(at)
            val key = Triple(s.id, on, today)
            if (!now.isBefore(start) && now.isBefore(start.plus(catchUp)) && fired.add(key)) Event(s, on) else null
        }
    }

    companion object {
        fun parse(hhmm: String): LocalTime? = runCatching { LocalTime.parse(hhmm.trim()) }.getOrNull()
    }
}
