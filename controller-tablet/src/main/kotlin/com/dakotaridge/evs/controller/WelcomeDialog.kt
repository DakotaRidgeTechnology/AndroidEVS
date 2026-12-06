package com.dakotaridge.evs.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.Welcome
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * "Welcome, the Johnson family" on chosen screens: now, or from an appointment's time, for
 * a while. Lists the welcomes up now and to come, each with Take down.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WelcomeDialog(
    state: ControlUiState,
    actions: ControlActions,
    selected: Set<String>,
    onClose: () -> Unit,
    nowMs: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    var text by remember { mutableStateOf("") }
    var subtitle by remember { mutableStateOf("") }
    // Where: the TVs tapped, if any, else the front desk if there is one.
    val places = buildList {
        if (selected.isNotEmpty()) add("${selected.size} selected TV" + (if (selected.size == 1) "" else "s") to Target.Tvs(selected.toList()))
        state.zones.filter { state.tvsIn(it.id).isNotEmpty() }.forEach { add(it.name to Target.InZone(it.id)) }
        add("All TVs" to Target.All)
    }
    var where by remember {
        mutableStateOf(if (selected.isNotEmpty()) places.first().second
            else places.firstOrNull { (it.second as? Target.InZone)?.zone == com.dakotaridge.evs.protocol.Zones.FRONT_DESK }?.second ?: places.first().second)
    }
    var startText by remember { mutableStateOf("") } // empty: now
    var minutes by remember { mutableStateOf(60) }
    val start = startText.trim().takeIf { it.isNotEmpty() }?.let { parseClock(it) }
    val startMs = start?.let { nextAt(it, nowMs(), zone) }
    val ready = text.isNotBlank() && (startText.isBlank() || start != null)

    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(720.dp),
        title = { Text("Welcome on screens") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (w in state.welcomes) {
                    val on = (w.startAtMs ?: 0) <= nowMs()
                    Card(
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(w.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    (if (on) "Up now on " else "${clock(w.startAtMs ?: 0, zone)} on ") + placeName(state, w.target) +
                                        " · until ${clock(w.endAtMs, zone)}",
                                    style = MaterialTheme.typography.bodyMedium, color = if (on) EvsColors.playing else EvsColors.muted,
                                )
                            }
                            OutlinedButton(onClick = { actions.deleteWelcome(w.id) }) { Text(if (on) "Take down" else "Cancel") }
                        }
                    }
                }
                if (state.welcomes.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                OutlinedTextField(text, { text = it.take(120) }, label = { Text("Welcome") }, placeholder = { Text("Welcome, the Johnson family") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(subtitle, { subtitle = it.take(160) }, label = { Text("Smaller line (optional)") },
                    placeholder = { Text("Design review · Lakeview residence") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Where", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((name, t) in places) FilterChip(selected = where == t, onClick = { where = t }, label = { Text(name) })
                }
                Text("When", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(selected = startText.isBlank(), onClick = { startText = "" }, label = { Text("Now") })
                    OutlinedTextField(startText, { startText = it.take(10) }, label = { Text("or at") }, placeholder = { Text("2:00 pm") },
                        singleLine = true, isError = startText.isNotBlank() && start == null, modifier = Modifier.width(160.dp))
                    startMs?.let { Text(dayAndClock(it, nowMs(), zone), color = EvsColors.muted) }
                }
                Text("For", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, m) in listOf("30 min" to 30, "1 hour" to 60, "2 hours" to 120, "4 hours" to 240, "8 hours" to 480))
                        FilterChip(selected = minutes == m, onClick = { minutes = m }, label = { Text(label) })
                }
            }
        },
        confirmButton = {
            Button(enabled = ready, onClick = {
                val from = startMs
                actions.saveWelcome(Welcome(text = text.trim(), subtitle = subtitle.trim().ifEmpty { null }, target = where,
                    startAtMs = from, endAtMs = (from ?: nowMs()) + minutes * 60_000L))
                text = ""; subtitle = ""; startText = ""
            }) { Text(if (startText.isBlank()) "Show now" else "Schedule") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private fun placeName(state: ControlUiState, t: Target): String = when (t) {
    Target.All -> "all TVs"
    is Target.InZone -> state.zoneName(t.zone)
    is Target.Tv -> state.fleet.firstOrNull { it.tvId == t.tvId }?.name ?: "1 TV"
    is Target.Tvs -> if (t.tvIds.size == 1) state.fleet.firstOrNull { it.tvId == t.tvIds[0] }?.name ?: "1 TV" else "${t.tvIds.size} TVs"
}

private val clockFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

internal fun clock(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().format(clockFormat).lowercase()

/** "today 2:00 pm" or "tomorrow 9:00 am". */
internal fun dayAndClock(ms: Long, nowMs: Long, zone: ZoneId): String {
    val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return (if (day == today) "today " else "tomorrow ") + clock(ms, zone)
}

/**
 * A time as people type it: "14:30", "2:30 pm", "2pm", "9", "930". A bare hour from 1 to 6
 * is taken as afternoon (office hours). Null when it isn't a time.
 */
internal fun parseClock(text: String): LocalTime? {
    val t = text.trim().lowercase(Locale.US).replace(".", "").replace(" ", "")
    val m = Regex("^(\\d{1,2})(?::?(\\d{2}))?(am|pm|a|p)?$").matchEntire(t) ?: return null
    var h = m.groupValues[1].toInt()
    val min = m.groupValues[2].ifEmpty { "0" }.toInt()
    val ap = m.groupValues[3]
    if (min > 59) return null
    when {
        ap.startsWith("p") -> { if (h !in 1..12) return null; if (h != 12) h += 12 }
        ap.startsWith("a") -> { if (h !in 1..12) return null; if (h == 12) h = 0 }
        h in 1..6 && m.groupValues[2].isEmpty() -> h += 12
        h > 23 -> return null
    }
    return LocalTime.of(h, min)
}

/** The next time the clock reads [t]: today, or tomorrow if that's past. */
internal fun nextAt(t: LocalTime, nowMs: Long, zone: ZoneId): Long {
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    var at = LocalDate.from(now).atTime(t).atZone(zone)
    if (!at.isAfter(now)) at = at.plusDays(1)
    return at.toInstant().toEpochMilli()
}
