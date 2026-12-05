package com.dakotaridge.evs.controller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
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

// Perimeter first: it is the showcase and has 7 of the 9 screens.
private val zoneOrder = listOf(Zone.PERIMETER, Zone.FRONT_DESK, Zone.CONFERENCE_ROOM)

@Composable
fun ControlScreen(vm: ControllerViewModel, input: MutableState<String>) {
    val fleet by vm.fleet.collectAsStateWithLifecycle()
    val connected by vm.connected.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf(setOf<String>()) }
    var loop by remember { mutableStateOf(true) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.errors.collect { snackbar.showSnackbar(it) } }

    val parsed = ContentParser.parse(input.value)

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("EVS Control", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.width(16.dp))
                StatusDot(connected)
                Text(
                    if (connected) "  Hub connected" else "  Looking for hub at ${vm.hubLocator.url()}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(12.dp))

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
                    Button(enabled = parsed != null, onClick = { vm.send(Target.InZone(zone), parsed!!, loop) }) {
                        Text("Show on ${zone.label}")
                    }
                }
                Button(enabled = parsed != null && selected.isNotEmpty(), onClick = { vm.send(Target.Tvs(selected.toList()), parsed!!, loop) }) {
                    Text("Show on selected (${selected.size})")
                }
                OutlinedButton(enabled = selected.isNotEmpty(), onClick = { vm.stop(Target.Tvs(selected.toList())) }) {
                    Text("Stop selected")
                }
                if (selected.isNotEmpty()) OutlinedButton(onClick = { selected = emptySet() }) { Text("Clear") }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()

            // ---- The TVs, grouped by zone ----
            val groups = zoneOrder.map { it.label to fleet.filter { tv -> tv.zone == it } } +
                ("Unassigned" to fleet.filter { it.zone == null })
            LazyVerticalGrid(columns = GridCells.Adaptive(240.dp), modifier = Modifier.fillMaxSize()) {
                groups.filter { it.second.isNotEmpty() }.forEach { (label, tvs) ->
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("$label (${tvs.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                    }
                    items(tvs, key = { it.tvId }) { tv ->
                        TvCard(
                            tv = tv,
                            isSelected = tv.tvId in selected,
                            onToggle = { selected = if (tv.tvId in selected) selected - tv.tvId else selected + tv.tvId },
                            vm = vm,
                        )
                    }
                }
                if (fleet.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("No TVs yet. Open EVS Player on each TV.", modifier = Modifier.padding(24.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvCard(tv: TvStatus, isSelected: Boolean, onToggle: () -> Unit, vm: ControllerViewModel) {
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.padding(6.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onToggle, onLongClick = { menu = true }),
            border = if (isSelected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
            colors = CardDefaults.cardColors(),
        ) {
            // Placeholder for the live thumbnail (planned): for now, what the hub knows.
            Box(Modifier.fillMaxWidth().height(120.dp).background(Color(0xFF0F172A)), contentAlignment = Alignment.Center) {
                Text(
                    tv.playback.externalActivity ?: tv.playback.source?.let { describe(it) } ?: "Idle",
                    color = if (tv.playback.externalActivity != null) Color(0xFFFBBF24) else Color.White,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp),
                )
            }
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(tv.online)
                Text("  ${tv.name}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (tv.playback.playing) Text("▶", color = Color(0xFF4ADE80))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (tv.playback.source != null) {
                zoneOrder.filter { it != tv.zone }.forEach { zone ->
                    DropdownMenuItem(text = { Text("Move to ${zone.label}") }, onClick = {
                        vm.move(tv.tvId, Target.InZone(zone), stopSource = true); menu = false
                    })
                    DropdownMenuItem(text = { Text("Copy to ${zone.label}") }, onClick = {
                        vm.move(tv.tvId, Target.InZone(zone), stopSource = false); menu = false
                    })
                }
                DropdownMenuItem(text = { Text("Stop") }, onClick = { vm.stop(Target.Tv(tv.tvId)); menu = false })
                HorizontalDivider()
            }
            (zoneOrder + listOf(null)).forEach { zone ->
                DropdownMenuItem(
                    text = { Text("Assign to ${zone?.label ?: "no zone"}") },
                    onClick = { vm.assign(tv.tvId, tv.name, zone); menu = false },
                )
            }
        }
    }
}

@Composable
private fun StatusDot(on: Boolean) {
    Box(Modifier.size(10.dp).background(if (on) Color(0xFF4ADE80) else Color(0xFFEF4444), CircleShape))
}

private fun describe(source: MediaSource): String = when (source) {
    is MediaSource.HubFile -> "Hub file: ${source.title}"
    is MediaSource.StreamUrl -> "Video: ${source.title}"
    is MediaSource.YouTube -> "YouTube: ${source.videoId}"
    is MediaSource.WebPage -> "Web page: ${source.title}"
}
