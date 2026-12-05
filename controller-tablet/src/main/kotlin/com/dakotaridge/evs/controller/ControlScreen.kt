package com.dakotaridge.evs.controller

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dakotaridge.evs.protocol.ContentParser
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.Zone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

// Perimeter first: it is the showcase and has 7 of the 9 screens.
private val zoneOrder = listOf(Zone.PERIMETER, Zone.FRONT_DESK, Zone.CONFERENCE_ROOM)

/**
 * The tablet's one screen. [initialSelected] and [openMenuFor] exist so screenshots can
 * show a selection or an open TV menu; the app leaves them empty.
 */
@Composable
fun ControlScreen(
    state: ControlUiState,
    actions: ControlActions,
    input: MutableState<String>,
    messages: Flow<String> = emptyFlow(),
    initialSelected: Set<String> = emptySet(),
    openMenuFor: String? = null,
    schedulesOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    val fleet = state.fleet
    val connected = state.connected
    var selected by remember { mutableStateOf(initialSelected) }
    var loop by remember { mutableStateOf(true) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { messages.collect { snackbar.showSnackbar(it) } }

    val parsed = ContentParser.parse(input.value)

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp, vertical = 8.dp).fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("EVS Control", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.width(16.dp))
                StatusDot(connected)
                Text(
                    if (connected) "  Hub connected"
                    else "  Looking for hub at ${state.hubUrl}" + (state.connectionError?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { schedulesOpen.value = true }) { Text("Display schedule…") }
                HubAddressButton(state.hubUrl, actions)
            }
            Spacer(Modifier.height(4.dp))

            // ---- What to show ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input.value,
                    onValueChange = { input.value = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("YouTube link, video URL, web page, or hub file (e.g. reel.mp4)") },
                    supportingText = { Text(parsed?.let { describe(it) } ?: "Paste or share a link") },
                )
                Spacer(Modifier.width(8.dp))
                Checkbox(checked = loop, onCheckedChange = { loop = it })
                Text("Loop")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                zoneOrder.forEach { zone ->
                    Button(enabled = parsed != null, onClick = { actions.send(Target.InZone(zone), parsed!!, loop) }) {
                        Text("Show on ${zone.label}")
                    }
                }
                Button(enabled = parsed != null && selected.isNotEmpty(), onClick = { actions.send(Target.Tvs(selected.toList()), parsed!!, loop) }) {
                    Text("Show on selected (${selected.size})")
                }
                OutlinedButton(enabled = selected.isNotEmpty(), onClick = { actions.stop(Target.Tvs(selected.toList())) }) {
                    Text("Stop selected")
                }
                if (selected.isNotEmpty()) OutlinedButton(onClick = { selected = emptySet() }) { Text("Clear") }
            }
            Spacer(Modifier.height(8.dp))
            StandbyRow(state, actions)
            Spacer(Modifier.height(4.dp))
            HorizontalDivider()

            // ---- The TVs: perimeter across the top, the two single-TV zones below, all on one screen ----
            val card: @Composable (TvStatus, Modifier) -> Unit = { tv, mod ->
                TvCard(
                    tv = tv,
                    isSelected = tv.tvId in selected,
                    onToggle = { selected = if (tv.tvId in selected) selected - tv.tvId else selected + tv.tvId },
                    actions = actions,
                    menuInitiallyOpen = tv.tvId == openMenuFor,
                    modifier = mod,
                )
            }
            val perimeter = fleet.filter { it.zone == Zone.PERIMETER }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                if (fleet.isEmpty()) Text("No TVs yet. Open EVS Player on each TV.", modifier = Modifier.padding(24.dp))
                if (perimeter.isNotEmpty()) {
                    ZoneHeader(Zone.PERIMETER.label, perimeter, actions, Target.InZone(Zone.PERIMETER))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Always 7 slots wide so cards keep their size when a TV is missing.
                        perimeter.forEach { card(it, Modifier.weight(1f)) }
                        repeat((7 - perimeter.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
                    }
                }
                val others = listOf(Zone.FRONT_DESK, Zone.CONFERENCE_ROOM).map { z -> z.label to Target.InZone(z) to fleet.filter { it.zone == z } } +
                    ("Unassigned" to null to fleet.filter { it.zone == null })
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(top = 8.dp)) {
                    others.filter { it.second.isNotEmpty() }.forEach { (head, tvs) ->
                        val (label, target) = head
                        Column {
                            ZoneHeader(label, tvs, actions, target)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                tvs.forEach { card(it, Modifier.width(220.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }
    if (schedulesOpen.value) SchedulesDialog(state.schedules, actions) { schedulesOpen.value = false }
}

/** Zone name, how many TVs, and its display power buttons. */
@Composable
private fun ZoneHeader(label: String, tvs: List<TvStatus>, actions: ControlActions, target: Target?) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).height(48.dp)) {
        Text("$label (${tvs.size})", style = MaterialTheme.typography.titleMedium)
        if (target != null) {
            val off = tvs.count { it.online && !it.playback.displayOn }
            if (off > 0) Text("  ·  $off display${if (off > 1) "s" else ""} off", color = Color(0xFF94A3B8))
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { actions.setPower(target, true) }) { Text("Displays on") }
            TextButton(onClick = { actions.setPower(target, false) }) { Text("Displays off") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvCard(tv: TvStatus, isSelected: Boolean, onToggle: () -> Unit, actions: ControlActions, menuInitiallyOpen: Boolean, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(menuInitiallyOpen) }
    val displayOff = tv.online && !tv.playback.displayOn
    Box(modifier) {
        Card(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onToggle, onLongClick = { menu = true }),
            border = if (isSelected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
            colors = CardDefaults.cardColors(),
        ) {
            // Placeholder for the live thumbnail (planned): for now, what the hub knows.
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(if (displayOff) Color.Black else Color(0xFF0F172A)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        !tv.online -> "Offline"
                        displayOff -> "Display off"
                        else -> tv.playback.externalActivity ?: tv.playback.source?.let { describe(it) } ?: "Standby screen"
                    },
                    color = when {
                        displayOff || !tv.online -> Color(0xFF64748B)
                        tv.playback.externalActivity != null -> Color(0xFFFBBF24)
                        else -> Color.White
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(6.dp),
                )
            }
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tv.online)
                Text(" ${tv.name}", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (tv.playback.playing) Text("▶", color = Color(0xFF4ADE80))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (tv.playback.source != null) {
                zoneOrder.filter { it != tv.zone }.forEach { zone ->
                    DropdownMenuItem(text = { Text("Move to ${zone.label}") }, onClick = {
                        actions.move(tv.tvId, Target.InZone(zone), stopSource = true); menu = false
                    })
                    DropdownMenuItem(text = { Text("Copy to ${zone.label}") }, onClick = {
                        actions.move(tv.tvId, Target.InZone(zone), stopSource = false); menu = false
                    })
                }
                DropdownMenuItem(text = { Text("Stop") }, onClick = { actions.stop(Target.Tv(tv.tvId)); menu = false })
                HorizontalDivider()
            }
            DropdownMenuItem(text = { Text(if (displayOff) "Turn display on" else "Turn display off") }, onClick = {
                actions.setPower(Target.Tv(tv.tvId), displayOff); menu = false
            })
            HorizontalDivider()
            (zoneOrder + listOf(null)).forEach { zone ->
                DropdownMenuItem(
                    text = { Text("Assign to ${zone?.label ?: "no zone"}") },
                    onClick = { actions.assign(tv.tvId, tv.name, zone); menu = false },
                )
            }
        }
    }
}

@Composable
private fun StatusDot(on: Boolean) {
    Box(Modifier.size(10.dp).background(if (on) Color(0xFF4ADE80) else Color(0xFFEF4444), CircleShape))
}

internal fun formatSize(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${(bytes + 500) / 1_000} KB"
    else -> "%.1f MB".format(bytes / 1_000_000.0)
}

private fun describe(source: MediaSource): String = when (source) {
    is MediaSource.HubFile -> "Hub file: ${source.title}"
    is MediaSource.StreamUrl -> "Video: ${source.title}"
    is MediaSource.YouTube -> "YouTube: ${source.videoId}"
    is MediaSource.WebPage -> "Web page: ${source.title}"
}

/** The company logo/video shown on every TV when nothing is playing. */
@Composable
private fun StandbyRow(state: ControlUiState, actions: ControlActions) {
    val standby = state.standby
    val uploading = state.uploading
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(actions::uploadStandby) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Standby screen:", style = MaterialTheme.typography.titleSmall)
        Text(
            when {
                uploading -> "Uploading…"
                standby == null -> "Default"
                else -> "${standby!!.fileName} (${standby!!.kind.name.lowercase()}, ${formatSize(standby!!.sizeBytes)})"
            },
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(enabled = !uploading, onClick = { pick.launch(arrayOf("image/*", "video/*")) }) { Text("Upload logo or video…") }
        if (standby != null) OutlinedButton(enabled = !uploading, onClick = { actions.resetStandby() }) { Text("Reset to default") }
    }
}

/** Set the hub address by hand when it can't be found automatically. */
@Composable
private fun HubAddressButton(hubUrl: String, actions: ControlActions) {
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    TextButton(onClick = { text = hubUrl; open = true }) { Text("Hub address…") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Hub address") },
        text = {
            Column {
                Text("Normally found automatically. Enter it only if the hub isn't found, e.g. ws://192.168.1.10:8080/ws")
                OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { actions.setHubAddress(text.trim()); open = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { actions.setHubAddress(null); open = false }) { Text("Find automatically") } },
    )
}
