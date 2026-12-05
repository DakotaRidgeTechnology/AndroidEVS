package com.dakotaridge.evs.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.dakotaridge.evs.protocol.TvStatus
import com.dakotaridge.evs.protocol.ZoneInfo
import com.dakotaridge.evs.protocol.Zones

/** Shown instead of the content controls while editing the layout. */
@Composable
internal fun EditBar(state: ControlUiState, actions: ControlActions) {
    var adding by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(vertical = 8.dp)) {
        Button(onClick = { adding = true }) { Text("+ Add zone") }
        Text(
            "Arrange TVs with the arrows on each one. Tap a TV to rename it, move it to another zone, find it (Identify) or remove it. " +
                "To add a TV, open EVS Player on it: it shows up under Unassigned.",
            style = MaterialTheme.typography.bodyMedium, color = Color(0xFF94A3B8), modifier = Modifier.weight(1f),
        )
    }
    if (adding) NameDialog("New zone", "", state.zones, null, onDismiss = { adding = false }) { name ->
        actions.saveZones(state.zones + ZoneInfo(Zones.newId(name, state.zones.map { it.id }), name))
        adding = false
    }
}

/** Rename, move earlier/later, delete: under a zone's name while editing. */
@Composable
internal fun ZoneEditControls(zoneId: String, state: ControlUiState, actions: ControlActions) {
    val zones = state.zones
    val i = zones.indexOfFirst { it.id == zoneId }
    if (i < 0) return
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    fun moveTo(j: Int) = actions.saveZones(zones.toMutableList().apply { add(j, removeAt(i)) })
    SmallTextButton("Rename") { renaming = true }
    SmallTextButton("Move left", enabled = i > 0) { moveTo(i - 1) }
    SmallTextButton("Move right", enabled = i < zones.lastIndex) { moveTo(i + 1) }
    SmallTextButton("Delete") { deleting = true }

    if (renaming) NameDialog("Rename zone", zones[i].name, zones, zoneId, onDismiss = { renaming = false }) { name ->
        actions.saveZones(zones.map { if (it.id == zoneId) it.copy(name = name) else it })
        renaming = false
    }
    if (deleting) {
        val count = state.tvsIn(zoneId).size
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete ${zones[i].name}?") },
            text = {
                Text(
                    (if (count > 0) "Its $count TV${if (count > 1) "s" else ""} will move to Unassigned. " else "") +
                        "Its display schedule is removed. Nothing on the TVs is changed."
                )
            },
            confirmButton = { TextButton(onClick = { actions.saveZones(zones.filter { it.id != zoneId }); deleting = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}

/** Ask for a zone name; refuses blanks and names already used by another zone. */
@Composable
private fun NameDialog(title: String, initial: String, zones: List<ZoneInfo>, editingId: String?, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val name = text.trim()
    val taken = zones.any { it.id != editingId && it.name.equals(name, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Zone name, e.g. Break room") },
                isError = taken, supportingText = { if (taken) Text("Another zone already has that name") })
        },
        confirmButton = { TextButton(enabled = name.isNotEmpty() && !taken, onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Everything about one TV's place in the setup: name, zone, find it, remove it. */
@Composable
internal fun TvEditDialog(tv: TvStatus, state: ControlUiState, actions: ControlActions, onClose: () -> Unit) {
    var name by remember(tv.tvId) { mutableStateOf(tv.name) }
    var zone by remember(tv.tvId) { mutableStateOf(tv.zone) }
    var confirmRemove by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(640.dp),
        title = { Text("Edit ${tv.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                Text("Zone", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (state.zones.map { it.id as String? to it.name } + (null to "Unassigned")).forEach { (id, label) ->
                        FilterChip(selected = zone == id, onClick = { zone = id }, label = { Text(label) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = tv.online, onClick = { actions.identify(tv.tvId) }) { Text("Identify") }
                    Text(
                        if (tv.online) "Shows \"${tv.name}\" in large type on the TV for 10 s" else "Offline: ${tv.model}",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8),
                    )
                }
                Spacer(Modifier.height(4.dp))
                if (!confirmRemove) {
                    TextButton(onClick = { confirmRemove = true }) { Text("Remove this TV…", color = Color(0xFFF87171)) }
                } else {
                    Text(
                        if (tv.online) "It's still connected, so it will come back under Unassigned. Unplug it first to remove it for good."
                        else "It disappears from the tablet. If it's plugged in again, it comes back under Unassigned.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { actions.forget(tv.tvId); onClose() }) { Text("Remove") }
                        TextButton(onClick = { confirmRemove = false }) { Text("Keep") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                if (name.trim() != tv.name || zone != tv.zone) actions.assign(tv.tvId, name.trim(), zone)
                onClose()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
