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
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import com.dakotaridge.evs.protocol.ZoneInfo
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The tablet's one screen. [initialSelected], [openMenuFor] and the open-dialog states exist
 * so screenshots can show them; the app leaves them at their defaults.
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
    editing: MutableState<Boolean> = remember { mutableStateOf(false) },
    editTvInitially: String? = null,
) {
    val fleet = state.fleet
    val connected = state.connected
    var selected by remember { mutableStateOf(initialSelected) }
    var loop by remember { mutableStateOf(true) }
    var editTv by remember { mutableStateOf(editTvInitially) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { messages.collect { snackbar.showSnackbar(it) } }

    val parsed = ContentParser.parse(input.value)

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp, vertical = 8.dp).fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (editing.value) "Edit layout" else "EVS Control", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.width(16.dp))
                StatusDot(connected)
                Text(
                    if (connected) "  Hub connected"
                    else "  Looking for hub at ${state.hubUrl}" + (state.connectionError?.let { " ($it)" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (editing.value) {
                    Button(onClick = { editing.value = false }) { Text("Done") }
                } else {
                    TextButton(onClick = { schedulesOpen.value = true }) { Text("Display schedule…") }
                    TextButton(onClick = { editing.value = true; selected = emptySet() }) { Text("Edit layout") }
                    HubAddressButton(state.hubUrl, actions)
                }
            }
            Spacer(Modifier.height(4.dp))

            if (editing.value) {
                EditBar(state, actions)
            } else {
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    state.zones.filter { z -> fleet.any { it.zone == z.id } }.forEach { zone ->
                        Button(enabled = parsed != null, onClick = { actions.send(Target.InZone(zone.id), parsed!!, loop) }) {
                            Text("Show on ${zone.name}")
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
            }
            Spacer(Modifier.height(4.dp))
            HorizontalDivider()

            // ---- The TVs, zone by zone, in the order set in Edit layout ----
            val sections = state.zones.map { it.id as String? to it.name } + (null to "Unassigned")
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Cards are sized so 7 fit across: a 7-TV zone fills one line, small zones share one.
                val gap = 8.dp
                val cardWidth = ((maxWidth - gap * 6) / 7).coerceAtLeast(150.dp)
                FlowRow(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (fleet.isEmpty() && !editing.value) Text("No TVs yet. Open EVS Player on each TV.", modifier = Modifier.padding(24.dp))
                    for ((zoneId, name) in sections) {
                        val tvs = state.tvsIn(zoneId)
                        // Empty zones only show while editing, so there's somewhere to put TVs.
                        if (tvs.isEmpty() && !(editing.value && zoneId != null)) continue
                        Column {
                            ZoneHeader(name, zoneId, tvs, state, actions, editing.value)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), maxItemsInEachRow = 7) {
                                tvs.forEachIndexed { i, tv ->
                                    TvCard(
                                        tv = tv,
                                        zones = state.zones,
                                        isSelected = tv.tvId in selected,
                                        onTap = {
                                            if (editing.value) editTv = tv.tvId
                                            else selected = if (tv.tvId in selected) selected - tv.tvId else selected + tv.tvId
                                        },
                                        actions = actions,
                                        menuInitiallyOpen = tv.tvId == openMenuFor,
                                        onEdit = { editTv = tv.tvId },
                                        editing = editing.value,
                                        onMove = { delta ->
                                            val ids = tvs.map { it.tvId }.toMutableList()
                                            val j = i + delta
                                            if (j in ids.indices) { ids[i] = ids[j].also { ids[j] = ids[i] }; actions.arrange(zoneId, ids) }
                                        },
                                        canMoveLeft = i > 0, canMoveRight = i < tvs.lastIndex,
                                        modifier = Modifier.width(cardWidth),
                                    )
                                }
                                if (tvs.isEmpty()) EmptyZone(Modifier.width(cardWidth))
                            }
                        }
                    }
                }
            }
        }
    }
    if (schedulesOpen.value) SchedulesDialog(state, actions) { schedulesOpen.value = false }
    editTv?.let { id -> fleet.firstOrNull { it.tvId == id } }?.let { tv -> TvEditDialog(tv, state, actions) { editTv = null } }
}

/** Zone name and count; below it the zone's display power, or its edit controls. */
@Composable
private fun ZoneHeader(name: String, zoneId: String?, tvs: List<TvStatus>, state: ControlUiState, actions: ControlActions, editing: Boolean) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$name (${tvs.size})", style = MaterialTheme.typography.titleMedium)
            val off = tvs.count { it.online && !it.playback.displayOn }
            if (off > 0 && !editing) Text("  ·  $off off", color = Color(0xFF94A3B8))
        }
        Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                zoneId == null -> Text(
                    if (editing) "New TVs appear here. Tap one to name it." else "Not in a zone yet",
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8),
                )
                editing -> ZoneEditControls(zoneId, state, actions)
                else -> {
                    Text("Displays", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    SmallTextButton("On") { actions.setPower(Target.InZone(zoneId), true) }
                    SmallTextButton("Off") { actions.setPower(Target.InZone(zoneId), false) }
                }
            }
        }
    }
}

@Composable
internal fun SmallTextButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(label) }
}

@Composable
private fun ArrowButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    if (!enabled) return
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(40.dp).background(Color(0x99000000), CircleShape),
    ) { Text(label, style = MaterialTheme.typography.titleLarge, color = Color.White) }
}

@Composable
private fun EmptyZone(modifier: Modifier) {
    Box(
        modifier.aspectRatio(16f / 11f).border(1.dp, Color(0xFF475569), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text("No TVs yet.\nTap a TV to move it here.", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvCard(
    tv: TvStatus,
    zones: List<ZoneInfo>,
    isSelected: Boolean,
    onTap: () -> Unit,
    actions: ControlActions,
    menuInitiallyOpen: Boolean,
    onEdit: () -> Unit,
    editing: Boolean,
    onMove: (Int) -> Unit,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(menuInitiallyOpen) }
    val displayOff = tv.online && !tv.playback.displayOn
    Box(modifier) {
        Card(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onTap, onLongClick = { if (!editing) menu = true }),
            border = if (isSelected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
            colors = CardDefaults.cardColors(),
        ) {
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
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 40.dp, vertical = 6.dp),
                )
                if (editing) {
                    // Reorder in place; tap the card for name, zone, identify and remove.
                    Box(Modifier.align(Alignment.CenterStart)) { ArrowButton("←", canMoveLeft) { onMove(-1) } }
                    Box(Modifier.align(Alignment.CenterEnd)) { ArrowButton("→", canMoveRight) { onMove(1) } }
                }
            }
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tv.online)
                Text(" ${tv.name}", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (editing) Text("Edit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                else if (tv.playback.playing) Text("▶", color = Color(0xFF4ADE80))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (tv.playback.source != null) {
                zones.filter { it.id != tv.zone }.forEach { zone ->
                    DropdownMenuItem(text = { Text("Move to ${zone.name}") }, onClick = {
                        actions.move(tv.tvId, Target.InZone(zone.id), stopSource = true); menu = false
                    })
                    DropdownMenuItem(text = { Text("Copy to ${zone.name}") }, onClick = {
                        actions.move(tv.tvId, Target.InZone(zone.id), stopSource = false); menu = false
                    })
                }
                DropdownMenuItem(text = { Text("Stop") }, onClick = { actions.stop(Target.Tv(tv.tvId)); menu = false })
                HorizontalDivider()
            }
            DropdownMenuItem(text = { Text(if (displayOff) "Turn display on" else "Turn display off") }, onClick = {
                actions.setPower(Target.Tv(tv.tvId), displayOff); menu = false
            })
            DropdownMenuItem(text = { Text("Identify (show name on TV)") }, onClick = { actions.identify(tv.tvId); menu = false })
            DropdownMenuItem(text = { Text("Edit name and zone…") }, onClick = { onEdit(); menu = false })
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
