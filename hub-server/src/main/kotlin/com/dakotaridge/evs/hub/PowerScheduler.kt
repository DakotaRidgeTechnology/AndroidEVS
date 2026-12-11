package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.PowerSchedule
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Decides when schedules fire. Pure: [due] is given the time, so tests control the clock.
 * An event fires once per day, at its time or within [catchUp] after it, so a hub that was
 * restarting at 07:30 still turns the displays on at 07:34. Moving a time to later today
 * makes it fire again at the new time. An event that reached no screen (none online yet,
 * e.g. just after a hub restart) is handed back with [missed] and tried again until the
 * catch-up window ends.
 */
class PowerScheduler(private val catchUp: Duration = Duration.ofMinutes(30)) {
    data class Event(val schedule: PowerSchedule, val on: Boolean, internal val key: Key)

    /** One transition of one schedule, on one day, at one time. */
    data class Key(val id: String, val on: Boolean, val day: LocalDate, val at: LocalTime)

    private val fired = HashSet<Key>()

    /** [event] reached no screen: try it again on the next [due] while still in its window. */
    fun missed(event: Event) { fired.remove(event.key) }

    fun due(schedules: List<PowerSchedule>, now: LocalDateTime): List<Event> {
        val today = now.toLocalDate()
        fired.removeIf { it.day.isBefore(today.minusDays(1)) }
        return schedules.filter { it.enabled && now.dayOfWeek.value in it.days }.flatMap { s ->
            listOfNotNull(
                parse(s.onAt)?.let { s to (true to it) },
                parse(s.offAt)?.let { s to (false to it) },
            )
        }.mapNotNull { (s, ev) ->
            val (on, at) = ev
            val start = today.atTime(at)
            val key = Key(s.id, on, today, at)
            if (!now.isBefore(start) && now.isBefore(start.plus(catchUp)) && fired.add(key)) Event(s, on, key) else null
        }
    }

    companion object {
        fun parse(hhmm: String): LocalTime? = runCatching { LocalTime.parse(hhmm.trim()) }.getOrNull()

        /**
         * The latest on/off among [schedules] at or before [now] (looking back a week), and
         * whether it was on. Null when none of them has run in that time.
         */
        fun lastTransition(schedules: List<PowerSchedule>, now: LocalDateTime): Pair<LocalDateTime, Boolean>? {
            var best: Pair<LocalDateTime, Boolean>? = null
            for (back in 0L..7L) {
                val day = now.toLocalDate().minusDays(back)
                for (s in schedules) {
                    if (!s.enabled || day.dayOfWeek.value !in s.days) continue
                    for ((on, text) in listOf(true to s.onAt, false to s.offAt)) {
                        val at = day.atTime(parse(text) ?: continue)
                        if (at.isAfter(now)) continue
                        // Same minute in two schedules: off wins, so a screen isn't left on by mistake.
                        val b = best
                        if (b == null || at.isAfter(b.first) || (at == b.first && !on)) best = at to on
                    }
                }
                if (best != null) return best
            }
            return null
        }
    }
}
