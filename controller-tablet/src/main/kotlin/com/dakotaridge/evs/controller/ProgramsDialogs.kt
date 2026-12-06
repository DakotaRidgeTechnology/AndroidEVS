package com.dakotaridge.evs.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.FilledTonalButton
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
import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.PlaylistInfo
import com.dakotaridge.evs.protocol.PlaylistItem
import com.dakotaridge.evs.protocol.Scene
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.VolumeChange

/** A playlist as the screens get it: its videos still in the library, in order (null if none). */
internal fun playlistSource(state: ControlUiState, p: PlaylistInfo): MediaSource.Playlist? {
    val items = p.videoIds.mapNotNull { id -> state.videos.firstOrNull { it.id == id } }
        .map { PlaylistItem(it.path, it.title, it.durationMs, it.overlay) }
    return if (items.isEmpty()) null else MediaSource.Playlist(p.id, p.name, items)
}

/**
 * Scenes: what every screen shows, saved under a name. One tap puts every screen back the
 * way it was saved; "Save what's showing" keeps the screens as they are now.
 */
@Composable
internal fun ScenesDialog(state: ControlUiState, actions: ControlActions, onClose: () -> Unit) {
    var naming by remember { mutableStateOf<Scene?>(null) }
    var newName by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(640.dp),
        title = { Text("Scenes") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (state.scenes.isEmpty()) "Set up the screens the way you like, then save that as a scene: one tap brings it all back."
                    else "Tap a scene to put every screen in it back the way it was saved.",
                    style = MaterialTheme.typography.bodyLarge, color = EvsColors.muted,
                )
                for (sc in state.scenes) {
                    Card(
                        onClick = { actions.recallScene(sc.id); onClose() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    ) {
                        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(sc.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(sceneSummary(state, sc), style = MaterialTheme.typography.bodyMedium, color = EvsColors.muted,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { naming = sc }) { Text("Replace…") }
                        }
                    }
                }
                Spacer(Modifier.padding(top = 4.dp))
                FilledTonalButton(onClick = { newName = "" }) { Text("Save what's showing as a new scene…") }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    newName?.let { n ->
        NameScene("New scene", n, onDismiss = { newName = null }) { actions.saveScene(it, null); newName = null }
    }
    naming?.let { sc ->
        NameScene("Replace “${sc.name}” with what's showing now?", sc.name, onDismiss = { naming = null }) {
            actions.saveScene(it, sc.id); naming = null
        }
    }
}

private fun sceneSummary(state: ControlUiState, sc: Scene): String {
    val shown = sc.screens.count { it.source != null }
    val standby = sc.screens.size - shown
    return listOfNotNull(
        "${sc.screens.size} screen" + if (sc.screens.size == 1) "" else "s",
        "$shown showing".takeIf { shown > 0 },
        "$standby on standby".takeIf { standby > 0 },
    ).joinToString(" · ")
}

@Composable
private fun NameScene(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text("Saves what every online screen shows now. Guests' shares aren't kept.", color = EvsColors.muted)
                OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        },
        confirmButton = { Button(enabled = text.isNotBlank(), onClick = { onSave(text.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Sound, zone by zone: the TVs' own volume (over HDMI-CEC, as with their remotes) and
 * mute. A TV that doesn't take volume over HDMI-CEC still mutes.
 */
@Composable
internal fun SoundDialog(state: ControlUiState, actions: ControlActions, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.width(640.dp),
        title = { Text("Sound") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val rows = listOf<Pair<String, Target>>("All TVs" to Target.All) +
                    state.zones.filter { z -> state.tvsIn(z.id).isNotEmpty() }.map { it.name to Target.InZone(it.id) }
                for ((name, target) in rows) {
                    val tvs = when (target) {
                        is Target.InZone -> state.tvsIn(target.zone)
                        else -> state.fleet
                    }.filter { it.online }
                    val muted = tvs.count { it.playback.muted }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    tvs.isEmpty() -> "None online"
                                    muted == tvs.size -> "Muted"
                                    muted > 0 -> "$muted of ${tvs.size} muted"
                                    else -> "Sound on"
                                },
                                style = MaterialTheme.typography.bodyMedium, color = if (muted > 0) EvsColors.offline else EvsColors.muted,
                            )
                        }
                        val on = tvs.isNotEmpty()
                        OutlinedButton(enabled = on, onClick = { actions.setVolume(target, VolumeChange.DOWN) }) { Text("Quieter") }
                        OutlinedButton(enabled = on, onClick = { actions.setVolume(target, VolumeChange.UP) }) { Text("Louder") }
                        if (muted == tvs.size && on) Button(onClick = { actions.setVolume(target, VolumeChange.UNMUTE) }) { Text("Unmute") }
                        else FilledTonalButton(enabled = on, onClick = { actions.setVolume(target, VolumeChange.MUTE) }) { Text("Mute") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}
