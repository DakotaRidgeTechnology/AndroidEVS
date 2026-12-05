package com.dakotaridge.evs.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dakotaridge.evs.protocol.PowerSchedule
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.Zone

private val zones = listOf(Zone.PERIMETER, Zone.FRONT_DESK, Zone.CONFERENCE_ROOM)
private val dayLetters = listOf("M", "T", "W", "T", "F", "S", "S")
private val hhmm = Regex("""([01]\d|2[0-3]):[0-5]\d""")

internal fun zoneScheduleId(zone: Zone) = "zone-${zone.name.lowercase()}"

/** The default the dialog offers for a zone with no schedule yet: off, weekday business hours. */
internal fun defaultSchedule(zone: Zone) =
    PowerSchedule(zoneScheduleId(zone), Target.InZone(zone), onAt = "07:30", offAt = "18:00", enabled = false)

/**
 * One on/off schedule per zone. Displays turn on (TV on, input switched to the box) and off
 * (TV standby) over HDMI-CEC at these times, by the hub's clock.
 */
@Composable
fun SchedulesDialog(current: List<PowerSchedule>, actions: ControlActions, onClose: () -> Unit) {
    val rows = remember(current) {
        mutableStateListOf(*zones.map { z -> current.firstOrNull { it.id == zoneScheduleId(z) } ?: defaultSchedule(z) }.toTypedArray())
    }
    val valid = rows.all { !it.enabled || (hhmm.matches(it.onAt) && hhmm.matches(it.offAt) && it.days.isNotEmpty()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Display schedule") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Turns TVs on and off through HDMI-CEC. Times are 24-hour, by the hub's clock.", style = MaterialTheme.typography.bodySmall)
                rows.forEachIndexed { i, s ->
                    val zone = (s.target as Target.InZone).zone
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(s.enabled, { rows[i] = s.copy(enabled = it) })
                        Text(zone.label, Modifier.width(140.dp))
                        OutlinedTextField(s.onAt, { rows[i] = s.copy(onAt = it.trim()) }, Modifier.width(110.dp),
                            label = { Text("On") }, singleLine = true, isError = s.enabled && !hhmm.matches(s.onAt), enabled = s.enabled)
                        OutlinedTextField(s.offAt, { rows[i] = s.copy(offAt = it.trim()) }, Modifier.width(110.dp),
                            label = { Text("Off") }, singleLine = true, isError = s.enabled && !hhmm.matches(s.offAt), enabled = s.enabled)
                        dayLetters.forEachIndexed { d, letter ->
                            val day = d + 1
                            FilterChip(
                                selected = day in s.days, enabled = s.enabled,
                                onClick = { rows[i] = s.copy(days = if (day in s.days) s.days - day else s.days + day) },
                                label = { Text(letter) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val others = current.filter { c -> zones.none { zoneScheduleId(it) == c.id } }
                actions.setSchedules(others + rows); onClose()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        modifier = Modifier.width(900.dp),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    )
}
