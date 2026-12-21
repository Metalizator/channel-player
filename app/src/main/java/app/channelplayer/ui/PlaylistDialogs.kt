package app.channelplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** "Add to playlist" for one track: pick a playlist, or type a name to make a new one. */
@Composable
fun AddToPlaylistDialog(vm: MainViewModel) {
    val pending by vm.addToPlaylistKey.collectAsStateWithLifecycle()
    val (kind, k) = pending ?: return
    val playlists by vm.playlistsOf(kind).collectAsStateWithLifecycle()
    var newName by remember(k) { mutableStateOf("") }
    val close = { vm.addToPlaylistKey.value = null }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add to playlist") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                playlists.forEach { (name, _) ->
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { vm.addToPlaylist(kind, name, k); close() }.padding(vertical = 12.dp),
                    )
                }
                if (playlists.isNotEmpty()) HorizontalDivider()
                OutlinedTextField(
                    newName, { newName = it },
                    label = { Text("New playlist") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.addToPlaylist(kind, newName, k); close() }, enabled = newName.isNotBlank()) { Text("Create and add") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** Asks for a name; used for New playlist and Rename. */
@Composable
fun PlaylistNameDialog(title: String, initial: String, confirm: String, allowEmpty: Boolean = false, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onDone(name) }, enabled = allowEmpty || name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

/**
 * "Playlist: All ▾" for one section (music, video or photo). The menu opens a playlist, makes a new one,
 * and, while one is open, pins, renames or deletes it. Everything is stacked in the one menu.
 */
@Composable
fun PlaylistBar(vm: MainViewModel, kind: String, allLabel: String, itemWord: String) {
    val lists by vm.playlistsOf(kind).collectAsStateWithLifecycle()
    val selected by vm.selectedPlaylist(kind).collectAsStateWithLifecycle()
    val pins by vm.pinnedPlaylists.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    val current = selected
    when (dialog) {
        "new" -> PlaylistNameDialog("New playlist", "", "Create") { n -> dialog = null; if (n != null) vm.createPlaylist(kind, n) }
        "rename" -> if (current != null) PlaylistNameDialog("Rename playlist", current, "Rename") { n -> dialog = null; if (n != null) vm.renamePlaylist(kind, current, n) }
        "delete" -> if (current != null) AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Delete \"$current\"?") },
            text = { Text("Only the playlist is deleted. The $itemWord stay in your channels.") },
            confirmButton = { TextButton(onClick = { dialog = null; vm.deletePlaylist(kind, current) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth()) {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null)
            Text(
                "  Playlist: " + (current ?: allLabel),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.Icon(Icons.Default.ArrowDropDown, null)
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 480.dp)) {
            androidx.compose.material3.DropdownMenuItem(text = { Text(allLabel) }, onClick = { open = false; vm.selectedPlaylist(kind).value = null })
            lists.forEach { (name, n) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text((if (vm.isPinned(kind, name, pins)) "📌 " else "") + "$name · $n", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    onClick = { open = false; vm.selectedPlaylist(kind).value = name },
                )
            }
            HorizontalDivider()
            androidx.compose.material3.DropdownMenuItem(text = { Text("New playlist…") }, onClick = { open = false; dialog = "new" })
            if (current != null) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(if (vm.isPinned(kind, current, pins)) "Unpin \"$current\"" else "Pin \"$current\" to top") },
                    onClick = { open = false; vm.togglePin(kind, current) },
                )
                androidx.compose.material3.DropdownMenuItem(text = { Text("Rename \"$current\"…") }, onClick = { open = false; dialog = "rename" })
                androidx.compose.material3.DropdownMenuItem(text = { Text("Delete \"$current\"…") }, onClick = { open = false; dialog = "delete" })
            }
        }
    }
}
