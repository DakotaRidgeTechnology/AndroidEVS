package com.dakotaridge.evs.controller

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.dakotaridge.evs.protocol.ContentParser
import com.dakotaridge.evs.protocol.LibraryVideo
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.ZoneInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What a TV is doing, as the dashboard shows it. */
internal enum class TileStatus(val label: String, val color: Color) {
    PLAYING("Playing", EvsColors.playing),
    SHOWING("Showing", EvsColors.playing),
    STANDBY("Standby", EvsColors.standby),
    CASTING("Guest casting", EvsColors.casting),
    IN_APP("In an app", EvsColors.casting),
    DISPLAY_OFF("Display off", EvsColors.off),
    OFFLINE("Offline", EvsColors.offline),
}

/** The streaming app the tablet opened that is in front on this TV (its name), else null. */
internal fun TvStatus.openedApp(): String? =
    playback.externalActivity?.takeIf { a -> com.dakotaridge.evs.protocol.StreamingApps.all.any { it.name == a } }

internal fun TvStatus.tileStatus(): TileStatus = when {
    !online -> TileStatus.OFFLINE
    !playback.displayOn -> TileStatus.DISPLAY_OFF
    openedApp() != null -> TileStatus.IN_APP
    playback.externalActivity != null -> TileStatus.CASTING
    playback.source is MediaSource.WebPage || playback.source is MediaSource.HubImage || playback.source is MediaSource.Slide -> TileStatus.SHOWING
    playback.source != null -> TileStatus.PLAYING
    else -> TileStatus.STANDBY
}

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
    standbyOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
    compact: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    videosOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
    initialVideo: LibraryVideo? = null,
    scenesOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
    soundOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
    adminOpen: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    welcomeOpen: MutableState<Boolean> = remember { mutableStateOf(false) },
    initialDeck: String? = null,
) {
    // The hub's admin page, full screen, behind its password.
    if (adminOpen.value) { AdminScreen(HubLocator.httpBase(state.hubUrl)) { adminOpen.value = false }; return }
    val fleet = state.fleet
    var selected by remember { mutableStateOf(initialSelected) }
    var loop by remember { mutableStateOf(true) }
    var editTv by remember { mutableStateOf(editTvInitially) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { messages.collect { snackbar.showSnackbar(it) } }
    val parsed = ContentParser.parse(input.value)
    // A video picked from the hub's library takes the place of a pasted link until cleared.
    var picked by remember { mutableStateOf(initialVideo) }
    // As the hub has it now: renamed meanwhile, the new title; deleted, back to the link box.
    val video = picked?.let { p -> state.videos.firstOrNull { it.id == p.id } }
    // Or a playlist, as it is now.
    var pickedList by remember { mutableStateOf<String?>(null) }
    val playlist = pickedList?.let { id -> state.playlists.firstOrNull { it.id == id } }?.let { playlistSource(state, it) }
    // Or a presentation, from its first page.
    var pickedDeck by remember { mutableStateOf(initialDeck) }
    val deck = pickedDeck?.let { id -> state.presentations.firstOrNull { it.id == id } }
    val chosen = video?.let { "Video" to it.title } ?: playlist?.let { "Playlist" to it.title } ?: deck?.let { "Presentation" to it.name }
    val send = Sender(video?.source ?: playlist ?: deck?.let { MediaSource.Slide(it.id, 1) } ?: parsed, loop, actions)
    // Back: first clears the selected screens, or leaves Edit layout; only then leaves the app.
    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty() || editing.value) {
        if (selected.isNotEmpty()) selected = emptySet() else editing.value = false
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 20.dp).fillMaxSize()) {
            Header(state, actions, editing, schedulesOpen, standbyOpen, compact, scenesOpen, soundOpen, adminOpen, welcomeOpen) { selected = emptySet() }
            if (editing.value) {
                EditBar(state, actions)
            } else {
                SendBar(input, parsed, chosen, { picked = null; pickedList = null; pickedDeck = null }, state.videos.size + state.presentations.size,
                    state.presentations.isNotEmpty(), { videosOpen.value = true },
                    loop, { loop = it }, selected, send, actions) { selected = emptySet() }
                if (selected.isNotEmpty()) QuickBar(state, fleet.filter { it.tvId in selected }, actions)
            }
            HorizontalDivider(Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)

            // ---- The TVs, zone by zone, in the order set in Edit layout ----
            val sections = state.zones.map { it.id as String? to it.name } + (null to "Unassigned")
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // As many columns as fit at >= 260 dp a tile (4 on a 10-11" tablet). A zone is a
                // block of whole tiles, so small zones share a row and the wall reads as a grid.
                // Compact: 7 across, so a 7-TV zone and the rest fit on one screen.
                val gap = if (compact.value) 10.dp else 16.dp
                val minTile = if (compact.value) 150.dp else 260.dp
                val columns = ((maxWidth + gap) / (minTile + gap)).toInt().coerceAtLeast(1)
                // 1 dp spare per tile: pixel rounding must never push the last tile onto a new row.
                val tileWidth = (maxWidth - gap * (columns - 1)) / columns - 1.dp
                FlowRow(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (fleet.isEmpty() && !editing.value) EmptyFleet()
                    for ((zoneId, name) in sections) {
                        val tvs = state.tvsIn(zoneId)
                        // Empty zones only show while editing, so there's somewhere to put TVs.
                        if (tvs.isEmpty() && !(editing.value && zoneId != null)) continue
                        // A one-TV zone gets two slots where its header needs them: in compact view,
                        // and while editing (four buttons).
                        val wide = (compact.value && columns >= 6) || (editing.value && columns >= 2)
                        val slots = if (wide) tvs.size.coerceAtLeast(2) else tvs.size
                        val tilesWide = slots.coerceIn(1, columns)
                        val blockWidth = tileWidth * tilesWide + gap * (tilesWide - 1) + 1.dp
                        Column(Modifier.width(blockWidth)) {
                            ZoneHeader(name, zoneId, tvs, state, actions, editing.value, send, oneLine = tilesWide >= (if (editing.value) 3 else 2) && !compact.value,
                                allSelected = tvs.isNotEmpty() && tvs.all { it.tvId in selected },
                                onSelectAll = { all -> selected = if (all) selected + tvs.map { it.tvId } else selected - tvs.map { it.tvId }.toSet() })
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), maxItemsInEachRow = columns) {
                                tvs.forEachIndexed { i, tv ->
                                    TvTile(
                                        tv = tv,
                                        state = state,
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
                                        compact = compact.value,
                                        modifier = Modifier.width(tileWidth),
                                    )
                                }
                                if (tvs.isEmpty()) EmptyZone(Modifier.width(tileWidth))
                            }
                        }
                    }
                }
            }
        }
    }
    if (schedulesOpen.value) SchedulesDialog(state, actions) { schedulesOpen.value = false }
    if (standbyOpen.value) StandbyDialog(state, actions) { standbyOpen.value = false }
    if (videosOpen.value) VideosDialog(state, { picked = it; pickedList = null; pickedDeck = null; videosOpen.value = false },
        { pickedList = it.id; picked = null; pickedDeck = null; videosOpen.value = false },
        { pickedDeck = it.id; picked = null; pickedList = null; videosOpen.value = false }) { videosOpen.value = false }
    if (welcomeOpen.value) WelcomeDialog(state, actions, selected, onClose = { welcomeOpen.value = false })
    if (scenesOpen.value) ScenesDialog(state, actions) { scenesOpen.value = false }
    if (soundOpen.value) SoundDialog(state, actions) { soundOpen.value = false }
    editTv?.let { id -> fleet.firstOrNull { it.tvId == id } }?.let { tv -> TvEditDialog(tv, state, actions) { editTv = null } }
}

/** Sends the parsed link, if any, to a target. */
private class Sender(val source: MediaSource?, val loop: Boolean, val actions: ControlActions) {
    val ready get() = source != null
    fun to(target: Target) { source?.let { actions.send(target, it, loop) } }
}

@Composable
private fun Header(
    state: ControlUiState, actions: ControlActions, editing: MutableState<Boolean>,
    schedulesOpen: MutableState<Boolean>, standbyOpen: MutableState<Boolean>, compact: MutableState<Boolean>,
    scenesOpen: MutableState<Boolean>, soundOpen: MutableState<Boolean>, adminOpen: MutableState<Boolean>,
    welcomeOpen: MutableState<Boolean>, clearSelection: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (editing.value) "Edit layout" else "EVS Control", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.width(16.dp))
        HubPill(state)
        Spacer(Modifier.weight(1f))
        if (editing.value) {
            Button(onClick = { editing.value = false }) { Text("Done") }
        } else {
            FilledTonalButton(onClick = { scenesOpen.value = true }) { Text("Scenes") }
            TextButton(onClick = { welcomeOpen.value = true }) { Text(if (state.welcomes.isEmpty()) "Welcome" else "Welcome (${state.welcomes.size})") }
            TextButton(onClick = { soundOpen.value = true }) { Text("Sound") }
            TextButton(onClick = { compact.value = !compact.value }) { Text(if (compact.value) "Large" else "Compact") }
            TextButton(onClick = { standbyOpen.value = true }) { Text("Standby") }
            TextButton(onClick = { schedulesOpen.value = true }) { Text("Schedule") }
            TextButton(onClick = { editing.value = true; clearSelection() }) { Text("Edit layout") }
            TextButton(onClick = { adminOpen.value = true }) { Text("Admin") }
            HubAddressButton(state, actions)
            state.update?.let { u ->
                Spacer(Modifier.width(8.dp))
                Button(onClick = actions::updateApp, enabled = !u.busy) { Text(if (u.busy) "Updating…" else "Update app") }
            }
        }
    }
}

/** Hub link status, with the reason when it's down. */
@Composable
private fun HubPill(state: ControlUiState) {
    val ok = state.connected
    val online = state.fleet.count { it.online }
    Pill(
        if (ok) "Hub connected · $online of ${state.fleet.size} TVs online"
        else "Hub not connected" + (state.connectionError?.let { ": $it" } ?: ""),
        if (ok) EvsColors.playing else EvsColors.offline,
        background = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** Paste a link, then send it with a zone's "Show here", or to the TVs tapped. */
@Composable
private fun SendBar(
    input: MutableState<String>, parsed: MediaSource?, video: Pair<String, String>?, clearVideo: () -> Unit,
    videoCount: Int, hasSlides: Boolean, openVideos: () -> Unit, loop: Boolean, setLoop: (Boolean) -> Unit,
    selected: Set<String>, send: Sender, actions: ControlActions, clearSelection: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (videoCount > 0) OutlinedButton(onClick = openVideos, modifier = Modifier.height(56.dp), shape = RoundedCornerShape(12.dp)) {
            Text(if (hasSlides) "Library ($videoCount)" else "Videos ($videoCount)", style = MaterialTheme.typography.bodyLarge)
        }
        if (video != null) OutlinedTextField(
            value = video.second,
            onValueChange = {},
            readOnly = true,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            leadingIcon = { Pill(video.first, EvsColors.primary, Modifier.padding(start = 12.dp)) },
            trailingIcon = { TextButton(onClick = clearVideo, modifier = Modifier.padding(end = 4.dp)) { Text("Clear") } },
            shape = RoundedCornerShape(12.dp),
        ) else OutlinedTextField(
            value = input.value,
            onValueChange = { input.value = it },
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            placeholder = { Text("Paste a YouTube link, video URL, web page, hub file (reel.mp4), or hdmi…") },
            trailingIcon = parsed?.let { { Pill(kindLabel(it), EvsColors.primary, Modifier.padding(end = 12.dp)) } },
            shape = RoundedCornerShape(12.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = loop, onCheckedChange = setLoop)
            Text("Loop", style = MaterialTheme.typography.bodyLarge)
        }
        if (selected.isEmpty()) {
            FilledTonalButton(enabled = send.ready, onClick = { send.to(Target.All) }) { Text("Show on all TVs") }
        } else {
            Button(enabled = send.ready, onClick = { send.to(Target.Tvs(selected.toList())) }) { Text("Show on ${selected.size} selected") }
            OutlinedButton(onClick = { actions.stop(Target.Tvs(selected.toList())) }) { Text("Stop") }
            TextButton(onClick = clearSelection) { Text("Clear") }
        }
    }
}

/** Zone name with what it's doing, and its actions (or its edit controls while editing). */
@Composable
private fun ZoneHeader(
    name: String, zoneId: String?, tvs: List<TvStatus>, state: ControlUiState, actions: ControlActions,
    editing: Boolean, send: Sender, oneLine: Boolean, allSelected: Boolean, onSelectAll: (Boolean) -> Unit,
) {
    val title: @Composable (Modifier) -> Unit = { mod ->
        Row(mod, verticalAlignment = Alignment.Bottom) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(10.dp))
            Text(zoneSummary(tvs), style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    // Wide zones: name and actions on one line. Narrow ones: actions under the name.
    if (oneLine) Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        title(Modifier.weight(1f))
        ZoneActions(zoneId, tvs, state, actions, editing, send, allSelected, onSelectAll)
    } else Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp)) {
        title(Modifier)
        Spacer(Modifier.height(6.dp))
        ZoneActions(zoneId, tvs, state, actions, editing, send, allSelected, onSelectAll)
    }
}

@Composable
private fun ZoneActions(
    zoneId: String?, tvs: List<TvStatus>, state: ControlUiState, actions: ControlActions,
    editing: Boolean, send: Sender, allSelected: Boolean, onSelectAll: (Boolean) -> Unit,
) {
        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                editing && zoneId != null -> ZoneEditControls(zoneId, state, actions)
                editing -> Text("New TVs appear here. Tap one to name it.", style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted)
                else -> {
                    if (zoneId != null) {
                        Button(enabled = send.ready, onClick = { send.to(Target.InZone(zoneId)) }, contentPadding = PaddingValues(horizontal = 16.dp)) {
                            Text("Show here")
                        }
                    }
                    if (tvs.size > 1) OutlinedButton(onClick = { onSelectAll(!allSelected) }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                        Text(if (allSelected) "Unselect" else "Select all")
                    }
                    if (zoneId != null) PowerToggle(zoneId, tvs, actions)
                }
            }
        }
}

/** Turns the zone's displays off, or on when they're all off. */
@Composable
private fun PowerToggle(zoneId: String, tvs: List<TvStatus>, actions: ControlActions) {
    val awake = tvs.filter { it.online }
    val allOff = awake.isNotEmpty() && awake.none { it.playback.displayOn }
    TextButton(onClick = { actions.setPower(Target.InZone(zoneId), allOff) }, contentPadding = PaddingValues(horizontal = 10.dp)) {
        Text(if (allOff) "Turn displays on" else "Displays off")
    }
}

private fun zoneSummary(tvs: List<TvStatus>): String {
    if (tvs.isEmpty()) return "no TVs"
    val counts = tvs.groupingBy { it.tileStatus() }.eachCount()
    return listOf(TileStatus.PLAYING, TileStatus.SHOWING, TileStatus.IN_APP, TileStatus.CASTING, TileStatus.STANDBY, TileStatus.DISPLAY_OFF, TileStatus.OFFLINE)
        .mapNotNull { s -> counts[s]?.let { "$it ${s.label.lowercase()}" } }
        .joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvTile(
    tv: TvStatus,
    state: ControlUiState,
    isSelected: Boolean,
    onTap: () -> Unit,
    actions: ControlActions,
    menuInitiallyOpen: Boolean,
    onEdit: () -> Unit,
    editing: Boolean,
    onMove: (Int) -> Unit,
    canMoveLeft: Boolean,
    canMoveRight: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(menuInitiallyOpen) }
    val status = tv.tileStatus()
    Box(modifier) {
        Card(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onTap, onLongClick = { if (!editing) menu = true }),
            shape = RoundedCornerShape(16.dp),
            border = if (isSelected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                Screen(tv, status, state, compact)
                Pill(status.label, status.color, Modifier.align(Alignment.TopStart).padding(if (compact) 6.dp else 10.dp), small = compact)
                if (isSelected) CheckBadge(Modifier.align(Alignment.TopEnd).padding(10.dp))
                else if (welcomeUp(state, tv)) Pill("Welcome", EvsColors.casting, Modifier.align(Alignment.TopEnd).padding(if (compact) 6.dp else 10.dp), small = compact)
                // A presentation: page back and forward right here.
                val slide = tv.playback.source as? MediaSource.Slide
                if (slide != null && !editing && tv.online && status == TileStatus.SHOWING) {
                    Box(Modifier.align(Alignment.CenterStart).padding(6.dp)) { ArrowButton("‹", slide.page > 1) { actions.showSlide(Target.Tv(tv.tvId), slide.deckId, slide.page - 1) } }
                    Box(Modifier.align(Alignment.CenterEnd).padding(6.dp)) { ArrowButton("›", slide.page < slide.pages) { actions.showSlide(Target.Tv(tv.tvId), slide.deckId, slide.page + 1) } }
                }
                if (editing) {
                    // Reorder in place; tap the tile for name, zone, identify and remove.
                    Box(Modifier.align(Alignment.CenterStart).padding(6.dp)) { ArrowButton("←", canMoveLeft) { onMove(-1) } }
                    Box(Modifier.align(Alignment.CenterEnd).padding(6.dp)) { ArrowButton("→", canMoveRight) { onMove(1) } }
                }
            }
            Row(Modifier.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tv.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (editing) Text("Edit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (tv.playback.source != null) {
                state.zones.filter { it.id != tv.zone }.forEach { zone ->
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
            val off = status == TileStatus.DISPLAY_OFF
            DropdownMenuItem(text = { Text(if (off) "Turn display on" else "Turn display off") }, onClick = {
                actions.setPower(Target.Tv(tv.tvId), off); menu = false
            })
            DropdownMenuItem(text = { Text(if (tv.playback.muted) "Unmute" else "Mute") }, onClick = {
                actions.setVolume(Target.Tv(tv.tvId), if (tv.playback.muted) com.dakotaridge.evs.protocol.VolumeChange.UNMUTE else com.dakotaridge.evs.protocol.VolumeChange.MUTE); menu = false
            })
            for (i in state.inputs) DropdownMenuItem(text = { Text("Show ${i.name}") }, onClick = {
                actions.send(Target.Tv(tv.tvId), i.source, loop = false); menu = false
            })
            (tv.playback.source as? MediaSource.Slide)?.let { sl ->
                if (sl.page < sl.pages) DropdownMenuItem(text = { Text("Next page (${sl.page + 1} of ${sl.pages})") }, onClick = {
                    actions.showSlide(Target.Tv(tv.tvId), sl.deckId, sl.page + 1); menu = false
                })
                if (sl.page > 1) DropdownMenuItem(text = { Text("Previous page") }, onClick = {
                    actions.showSlide(Target.Tv(tv.tvId), sl.deckId, sl.page - 1); menu = false
                })
                if (sl.page > 1) DropdownMenuItem(text = { Text("First page") }, onClick = {
                    actions.showSlide(Target.Tv(tv.tvId), sl.deckId, 1); menu = false
                })
            }
            if (tv.playback.externalActivity != null) DropdownMenuItem(text = { Text("Back to EVS") }, onClick = {
                actions.openApp(Target.Tv(tv.tvId), null); menu = false
            })
            for (app in com.dakotaridge.evs.protocol.StreamingApps.all.filter { it.id in tv.apps && it.name != tv.openedApp() })
                DropdownMenuItem(text = { Text("Open ${app.name}") }, onClick = { actions.openApp(Target.Tv(tv.tvId), app.id); menu = false })
            DropdownMenuItem(text = { Text("Identify (show name on TV)") }, onClick = { actions.identify(tv.tvId); menu = false })
            DropdownMenuItem(text = { Text("Edit name and zone…") }, onClick = { onEdit(); menu = false })
        }
    }
}

/** The tile's picture of what the TV shows. */
@Composable
private fun Screen(tv: TvStatus, status: TileStatus, state: ControlUiState, compact: Boolean) {
    val source = tv.playback.source
    val big = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
    val pad = if (compact) 8.dp else 14.dp
    // The TV's own picture of its screen, when it sends one (players from this version on).
    val thumb = state.thumbnails[tv.tvId]
    if (thumb != null && status in setOf(TileStatus.STANDBY, TileStatus.PLAYING, TileStatus.SHOWING)) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.BottomStart) {
            Image(thumb, "What ${tv.name} shows", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (source != null) Box(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6060A12)))),
            ) {
                Column(Modifier.padding(start = pad, end = pad, top = pad * 2, bottom = pad)) {
                    if (!compact) Text(kindLabel(source), style = MaterialTheme.typography.labelLarge, color = EvsColors.standby)
                    Text(shortTitle(source), style = big, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        return
    }
    when (status) {
        TileStatus.STANDBY -> Box(Modifier.fillMaxSize().background(EvsColors.screenDark), contentAlignment = Alignment.Center) {
            val logo = state.standbyImage
            if (logo != null) {
                Image(logo, "Standby screen", Modifier.standbyLogo(logo), contentScale = ContentScale.Fit)
            } else {
                Text(if (state.standby?.kind?.name == "VIDEO") "Standby video" else "Standby screen",
                    style = MaterialTheme.typography.titleMedium, color = EvsColors.muted)
            }
        }
        TileStatus.PLAYING, TileStatus.SHOWING -> Box(
            Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF15365A), Color(0xFF0A1424)), Offset.Zero, Offset(600f, 400f))),
            contentAlignment = Alignment.BottomStart,
        ) {
            Column(Modifier.padding(pad)) {
                if (!compact) Text(source?.let(::kindLabel) ?: "", style = MaterialTheme.typography.labelLarge, color = EvsColors.standby)
                Text(source?.let(::shortTitle) ?: "", style = big, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        TileStatus.CASTING -> Box(
            Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF4A3208), Color(0xFF1A1206)), Offset.Zero, Offset(600f, 400f))),
            contentAlignment = Alignment.BottomStart,
        ) {
            Column(Modifier.padding(pad)) {
                Text("A guest is casting", style = big, color = EvsColors.casting)
                if (!compact) Text("Chromecast built-in", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFDE68A))
            }
        }
        TileStatus.IN_APP -> Box(
            Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF3B1020), Color(0xFF14070C)), Offset.Zero, Offset(600f, 400f))),
            contentAlignment = Alignment.BottomStart,
        ) {
            Column(Modifier.padding(pad)) {
                Text(tv.openedApp() ?: "", style = big, color = Color.White)
                if (!compact) Text("Use the TV remote · Back to EVS in the menu", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFBCFE8))
            }
        }
        TileStatus.DISPLAY_OFF -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Display off", style = MaterialTheme.typography.titleMedium, color = EvsColors.off)
                if (!compact) Text("Long-press to turn on", style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))
            }
        }
        TileStatus.OFFLINE -> Box(Modifier.fillMaxSize().background(Color(0xFF1C1116)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Not connected", style = MaterialTheme.typography.titleMedium, color = EvsColors.offline)
                if (!compact) Text("Check the box's power and network", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB08A8F))
            }
        }
    }
}

/** A small rounded label with a coloured dot. */
@Composable
internal fun Pill(text: String, color: Color, modifier: Modifier = Modifier, background: Color = Color(0xD9060A12), small: Boolean = false) {
    Row(
        modifier.background(background, RoundedCornerShape(50)).padding(horizontal = if (small) 8.dp else 10.dp, vertical = if (small) 3.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(7.dp))
        Text(text, style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CheckBadge(modifier: Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onPrimary
    Canvas(modifier.size(30.dp)) {
        drawCircle(primary)
        val w = size.width
        val stroke = w * 0.11f
        drawLine(ink, Offset(w * 0.28f, w * 0.52f), Offset(w * 0.44f, w * 0.68f), stroke, StrokeCap.Round)
        drawLine(ink, Offset(w * 0.44f, w * 0.68f), Offset(w * 0.73f, w * 0.36f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun ArrowButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    if (!enabled) return
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(48.dp).background(Color(0xCC000000), CircleShape),
    ) { Text(label, style = MaterialTheme.typography.headlineSmall, color = Color.White) }
}

@Composable
internal fun SmallTextButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
}

@Composable
private fun EmptyZone(modifier: Modifier) {
    Box(
        modifier.aspectRatio(16f / 11f).border(1.5.dp, Color(0xFF475569), RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text("No TVs yet.\nTap a TV and pick this zone.", color = EvsColors.muted, style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun EmptyFleet() {
    Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("No TVs yet", style = MaterialTheme.typography.titleLarge)
        Text("Open EVS Player on each TV; they appear here automatically.", style = MaterialTheme.typography.bodyLarge, color = EvsColors.muted)
    }
}

internal fun kindLabel(source: MediaSource): String = when (source) {
    is MediaSource.HubFile -> "Video file"
    is MediaSource.StreamUrl -> "Video stream"
    is MediaSource.YouTube -> "YouTube"
    is MediaSource.WebPage -> "Web page"
    is MediaSource.HubImage -> "Photo"
    is MediaSource.LiveStream -> "Live"
    is MediaSource.Playlist -> "Playlist"
    is MediaSource.Slide -> "Presentation \u00B7 page ${source.page} of ${source.pages}"
}

/** A title that fits a tile: file names without folders, pages without the scheme. */
internal fun shortTitle(source: MediaSource): String = when (source) {
    is MediaSource.HubFile -> source.title.substringAfterLast('/')
    is MediaSource.StreamUrl -> source.title.substringAfterLast('/').substringBefore('?').ifEmpty { source.title }
    is MediaSource.YouTube -> if (source.title.startsWith("YouTube ")) source.videoId else source.title
    is MediaSource.WebPage -> source.title.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
    is MediaSource.HubImage -> source.title.substringAfterLast('/')
    is MediaSource.LiveStream -> source.title
    is MediaSource.Playlist -> source.title
    is MediaSource.Slide -> source.title
}

internal fun formatSize(bytes: Long): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${(bytes + 500) / 1_000} KB"
    else -> "%.1f MB".format(bytes / 1_000_000.0)
}

/** The company logo/video every TV shows when nothing is playing. */
@Composable
private fun StandbyDialog(state: ControlUiState, actions: ControlActions, onClose: () -> Unit) {
    val standby = state.standby
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(actions::uploadStandby) }
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(640.dp),
        title = { Text("Standby screen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Every TV shows this when nothing is playing: a logo image, or a short looping video.",
                    style = MaterialTheme.typography.bodyLarge, color = EvsColors.muted)
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(EvsColors.screenDark, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val logo = state.standbyImage
                    when {
                        logo != null -> Image(logo, "Standby screen", Modifier.standbyLogo(logo), contentScale = ContentScale.Fit)
                        standby != null -> Text("Looping video: ${standby.fileName}", color = EvsColors.muted)
                        else -> Text("Default (EVS Player)", color = EvsColors.muted)
                    }
                }
                Text(
                    when {
                        state.uploading -> "Uploading…"
                        standby == null -> "Using the default screen"
                        else -> "${standby.fileName} · ${standby.kind.name.lowercase()} · ${formatSize(standby.sizeBytes)}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.uploading, onClick = { pick.launch(arrayOf("image/*", "video/*")) }) { Text("Upload logo or video…") }
                    if (standby != null) OutlinedButton(enabled = !state.uploading, onClick = { actions.resetStandby() }) { Text("Use default") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/**
 * The hub's video library (uploaded on its admin page). Tap one, then show it with a zone's
 * "Show here" or on the TVs tapped, like a pasted link; each row says where it's on now.
 */
@Composable
private fun VideosDialog(
    state: ControlUiState, onPick: (LibraryVideo) -> Unit, onPickList: (com.dakotaridge.evs.protocol.PlaylistInfo) -> Unit,
    onPickDeck: (com.dakotaridge.evs.protocol.Presentation) -> Unit, onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(640.dp),
        title = { Text(if (state.presentations.isEmpty()) "Videos on the hub" else "Videos and presentations on the hub") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pick one, then tap \"Show here\" on a zone, or tap TVs and \"Show on selected\". Add videos and presentations on the hub's admin page.",
                    style = MaterialTheme.typography.bodyLarge, color = EvsColors.muted)
                // Presentations: drawings and renderings for a meeting, paged from the tablet.
                for (d in state.presentations) {
                    val on = state.fleet.filter { it.online && (it.playback.source as? MediaSource.Slide)?.deckId == d.id }
                    Card(
                        onClick = { onPickDeck(d) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Pill("Presentation", EvsColors.casting)
                                Spacer(Modifier.width(10.dp))
                                Text(d.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(if (d.pages == 1) "1 page" else "${d.pages} pages", style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted)
                            }
                            if (on.isNotEmpty()) Text("▶ On " + on.joinToString(", ") { "${it.name} (page ${(it.playback.source as MediaSource.Slide).page})" },
                                style = MaterialTheme.typography.bodyMedium, color = EvsColors.playing, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                // Playlists first: a set of walkthroughs one after another.
                for (p in state.playlists) {
                    val src = playlistSource(state, p) ?: continue
                    val on = state.fleet.filter { it.online && (it.playback.source as? MediaSource.Playlist)?.id == p.id }.map { it.name }
                    Card(
                        onClick = { onPickList(p) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Pill("Playlist", EvsColors.primary)
                                Spacer(Modifier.width(10.dp))
                                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(src.items.joinToString(" → ") { it.title }, style = MaterialTheme.typography.bodyMedium,
                                color = EvsColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (on.isNotEmpty()) Text("▶ On " + on.joinToString(", "), style = MaterialTheme.typography.bodyMedium,
                                color = EvsColors.playing, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                for (v in state.videos) {
                    val on = state.fleet.filter { it.online && (it.playback.source as? MediaSource.HubFile)?.path == v.path }.map { it.name }
                    Card(
                        onClick = { onPick(v) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(v.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (on.isNotEmpty()) Text("▶ On " + on.joinToString(", "), style = MaterialTheme.typography.bodyMedium,
                                color = EvsColors.playing, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/**
 * As the TVs show it: a 16:9 slide fills the screen; a logo sits in the middle with room
 * around it (60% of the width, half the height at most).
 */
private fun Modifier.standbyLogo(logo: androidx.compose.ui.graphics.ImageBitmap): Modifier =
    if (logo.height > 0 && logo.width.toFloat() / logo.height in 1.6f..1.9f) fillMaxSize()
    else fillMaxWidth(0.6f).fillMaxHeight(0.5f)

/** Set the hub address by hand when it can't be found automatically. */
@Composable
private fun HubAddressButton(state: ControlUiState, actions: ControlActions) {
    val hubUrl = state.hubUrl
    var open by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    TextButton(onClick = { text = hubUrl; open = true }) { Text("Hub…") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Hub address") },
        text = {
            Column {
                Text("Normally found automatically. Enter it only if the hub isn't found, e.g. ws://192.168.1.10:8080/ws")
                OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                // Updates normally show up by themselves ("Update app" at the top) when the hub
                // has a newer build; this asks now.
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EVS Control build ${state.appBuild}", modifier = Modifier.weight(1f), color = EvsColors.muted)
                    OutlinedButton(onClick = { actions.checkForAppUpdate() }) { Text("Check for updates") }
                }
                // A tablet on the wall: kept on EVS Control (README: "Locking down the tablet").
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
                Text("This tablet", style = MaterialTheme.typography.titleSmall)
                var keepOn by remember { mutableStateOf(activity?.let { TabletLock.keepOnWhileCharging(it) } ?: false) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Keep the screen on while charging", modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(keepOn, { on -> keepOn = on; activity?.let { TabletLock.setKeepOnWhileCharging(it, on) } })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = { activity?.let { TabletLock.pin(it) }; open = false }) { Text("Lock to EVS Control") }
                    OutlinedButton(onClick = { activity?.let { TabletLock.openHomeSettings(it) } }) { Text("Home screen…") }
                    OutlinedButton(onClick = { activity?.let { TabletLock.openAndroidSettings(it) } }) { Text("Android settings") }
                }
                Text("Locked: hold Back and Overview together to unlock.", style = MaterialTheme.typography.bodySmall, color = EvsColors.muted,
                    modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton(onClick = { actions.setHubAddress(text.trim()); open = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { actions.setHubAddress(null); open = false }) { Text("Find automatically") } },
    )
}

/**
 * Quick controls for the TVs tapped: display on/off, sound, and an HDMI input on the hub
 * (a capture card) to show on them.
 */
@Composable
private fun QuickBar(state: ControlUiState, tvs: List<TvStatus>, actions: ControlActions) {
    val target = Target.Tvs(tvs.map { it.tvId })
    val n = tvs.size
    val allOff = tvs.isNotEmpty() && tvs.all { !it.playback.displayOn }
    val allMuted = tvs.isNotEmpty() && tvs.all { it.playback.muted }
    var inputsOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (n == 1) tvs[0].name else "$n TVs", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(6.dp))
        if (allOff) Button(onClick = { actions.setPower(target, true) }) { Text("Display on") }
        else OutlinedButton(onClick = { actions.setPower(target, false) }) { Text("Display off") }
        if (allMuted) Button(onClick = { actions.setVolume(target, com.dakotaridge.evs.protocol.VolumeChange.UNMUTE) }) { Text("Unmute") }
        else OutlinedButton(onClick = { actions.setVolume(target, com.dakotaridge.evs.protocol.VolumeChange.MUTE) }) { Text("Mute") }
        OutlinedButton(onClick = { actions.setVolume(target, com.dakotaridge.evs.protocol.VolumeChange.DOWN) }) { Text("Vol \u2212") }
        OutlinedButton(onClick = { actions.setVolume(target, com.dakotaridge.evs.protocol.VolumeChange.UP) }) { Text("Vol +") }
        Box {
            FilledTonalButton(onClick = { inputsOpen = true }) { Text("Input \u25BE") }
            DropdownMenu(expanded = inputsOpen, onDismissRequest = { inputsOpen = false }) {
                if (state.inputs.isEmpty()) DropdownMenuItem(
                    text = { Text("No HDMI inputs on the hub", color = EvsColors.muted) }, enabled = false, onClick = {},
                )
                for (i in state.inputs) DropdownMenuItem(
                    text = { Text(i.name) },
                    onClick = { actions.send(target, i.source, loop = false); inputsOpen = false },
                )
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Standby screen") }, onClick = { actions.stop(target); inputsOpen = false })
            }
        }
        // A presentation on the selected TVs: page them together (from the first one's page).
        val slides = tvs.mapNotNull { it.playback.source as? MediaSource.Slide }
        slides.firstOrNull()?.takeIf { s0 -> slides.size == tvs.size && slides.all { it.deckId == s0.deckId } }?.let { s0 ->
            OutlinedButton(enabled = s0.page > 1, onClick = { actions.showSlide(target, s0.deckId, s0.page - 1) }) { Text("\u2039 Page") }
            Text("${s0.page} / ${s0.pages}", style = MaterialTheme.typography.titleMedium)
            Button(enabled = s0.page < s0.pages, onClick = { actions.showSlide(target, s0.deckId, s0.page + 1) }) { Text("Page \u203A") }
        }
        // Netflix and the like: only the apps some selected TV has (boxes set up without
        // them, e.g. with provision-tv.sh but no --streaming, offer none).
        val apps = com.dakotaridge.evs.protocol.StreamingApps.all.filter { a -> tvs.any { a.id in it.apps } }
        val inApp = tvs.any { it.playback.externalActivity != null }
        if (apps.isNotEmpty() || inApp) Box {
            var appsOpen by remember { mutableStateOf(false) }
            FilledTonalButton(onClick = { appsOpen = true }) { Text("Open app \u25BE") }
            DropdownMenu(expanded = appsOpen, onDismissRequest = { appsOpen = false }) {
                for (a in apps) {
                    val missing = tvs.count { a.id !in it.apps }
                    DropdownMenuItem(
                        text = { Text(if (missing == 0) a.name else "${a.name}  (not on $missing)") },
                        onClick = { actions.openApp(target, a.id); appsOpen = false },
                    )
                }
                if (apps.isNotEmpty()) HorizontalDivider()
                DropdownMenuItem(text = { Text("Back to EVS") }, onClick = { actions.openApp(target, null); appsOpen = false })
            }
        }
    }
}

/** Is a welcome up on [tv] now (the tablet's clock)? */
internal fun welcomeUp(state: ControlUiState, tv: TvStatus, nowMs: Long = System.currentTimeMillis()): Boolean = state.welcomes.any { w ->
    (w.startAtMs ?: 0) <= nowMs && w.endAtMs > nowMs && when (val t = w.target) {
        Target.All -> true
        is Target.InZone -> tv.zone == t.zone
        is Target.Tv -> tv.tvId == t.tvId
        is Target.Tvs -> tv.tvId in t.tvIds
    }
}
