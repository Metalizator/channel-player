package app.channelplayer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** "Filter and sort" for Music: one button, with a short summary of what's set. */
@Composable
fun MusicFilterButton(vm: MainViewModel) {
    val f by vm.musicFilter.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var covers by remember { mutableStateOf(false) }
    val summary = listOf("artist", "album", "genre", "year").mapNotNull { by -> f.get(by).takeIf { it.isNotEmpty() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Default.FilterList, null)
            Text(
                "  " + (if (summary.isEmpty()) "Filter and sort" else "Filter: " + summary.joinToString(" · ")),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (f.active) IconButton(onClick = { vm.musicFilter.value = f.copy(artist = "", album = "", genre = "", year = "") }) {
            Icon(Icons.Default.Close, "Clear all filters")
        }
        IconButton(onClick = { covers = true }) { Icon(Icons.Default.Image, "Find missing covers") }
    }
    if (open) MusicFilterDialog(vm) { open = false }
    if (covers) CoverFinderDialog(vm) { covers = false }
}

@Composable
private fun MusicFilterDialog(vm: MainViewModel, onClose: () -> Unit) {
    val f by vm.musicFilter.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf("") }
    if (picking.isNotEmpty()) {
        val by = picking
        val values = remember(by, f) { vm.filterValues(by) }
        FilterPicker(by.replaceFirstChar { it.uppercase() }, values, onPick = { vm.musicFilter.value = f.with(by, it); picking = "" }, onClose = { picking = "" })
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Filter and sort") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("artist", "album", "genre", "year").forEach { by ->
                    ChoiceButton(by.replaceFirstChar { it.uppercase() }, f.get(by).ifEmpty { "All" }) { picking = by }
                }
                ChoiceRow(
                    "Sort by",
                    listOf("Newest first" to "added", "Title" to "title", "Artist" to "artist", "Album" to "album", "Year" to "year", "Genre" to "genre"),
                    f.sort,
                ) { vm.musicFilter.value = f.copy(sort = it) }
                if (f.active) OutlinedButton(
                    onClick = { vm.musicFilter.value = f.copy(artist = "", album = "", genre = "", year = "") },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Clear all filters") }
                Text(
                    "Album, genre and year come from the tags inside synced songs, so other songs show as Unknown.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

/** A row like ChoiceRow, but opens a searchable list instead of a short menu. */
@Composable
fun ChoiceButton(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.4f, fill = false))
        Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
    }
}

/** Picks one value of a tag, with a search field for long lists like artists. */
@Composable
fun FilterPicker(title: String, values: List<Pair<String, Int>>, onPick: (String) -> Unit, onClose: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(values, q) { values.filter { q.isBlank() || it.first.contains(q.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = q, onValueChange = { q = it }, singleLine = true,
                    placeholder = { Text("Search") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item {
                        Text("All", Modifier.fillMaxWidth().clickable { onPick("") }.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary)
                    }
                    items(shown, key = { it.first }) { (v, n) ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(v) }.padding(vertical = 12.dp)) {
                            Text(v, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("$n", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** In Music, with the sync channel picked: sync status, speed, Pause/Resume and a way to the sync settings. */
@Composable
fun SyncBar(vm: MainViewModel, onOpenSync: () -> Unit) {
    val status by vm.syncStatus.collectAsStateWithLifecycle()
    vm.syncSettingsChanged.collectAsStateWithLifecycle().value
    val paused = vm.prefs.syncPaused
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (status.running) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.size(8.dp)) }
        Text(
            when {
                status.running -> "Syncing · " + formatSpeed(status.speed)
                paused -> "Sync paused"
                else -> "Sync: idle"
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        when {
            status.running -> TextButton(onClick = { vm.pauseSync() }, enabled = !status.stopping) { Text(if (status.stopping) "Pausing…" else "Pause") }
            paused -> TextButton(onClick = { vm.resumeSync() }) { Text("Resume") }
            else -> TextButton(onClick = { vm.syncNow() }) { Text("Sync now") }
        }
        IconButton(onClick = onOpenSync) { Icon(Icons.Default.Settings, "Sync settings") }
    }
}

/** In Music, for a channel that isn't saved to the phone: a one-line offer, closable for good. */
@Composable
fun PhoneHint(vm: MainViewModel, chatId: Long) {
    var dialog by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("This channel isn't saved to your phone", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = { dialog = true }) { Text("Save to phone") }
        IconButton(onClick = { vm.prefs.hidePhoneHint(chatId) }) { Icon(Icons.Default.Close, "Don't show again for this channel") }
    }
    if (dialog) SaveToPhoneDialog(vm, chatId) { dialog = false }
}

/**
 * Save a channel's songs to the phone: shows how many and how big, all or only new songs, then the
 * folder. The folder picker opens once; after that every channel gets its own folder inside it.
 */
@Composable
fun SaveToPhoneDialog(vm: MainViewModel, chatId: Long, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stats by produceState<Pair<Int, Long>?>(null, chatId) { value = vm.channelSongStats(chatId) }
    var allSongs by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val title = vm.channels.collectAsStateWithLifecycle().value.firstOrNull { it.chatId == chatId }?.title ?: "this channel"
    fun start(parent: android.net.Uri) {
        busy = true
        scope.launch {
            error = vm.startPhoneCopy(chatId, allSongs, parent)
            busy = false
            if (error == null) onClose()
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                start(uri)
            } catch (e: Exception) {
                error = "Couldn't use that folder: ${e.message}"
            }
        }
    }
    val parent = vm.prefs.phoneParent?.let(android.net.Uri::parse)?.takeIf { p ->
        context.contentResolver.persistedUriPermissions.any { it.uri == p && it.isWritePermission }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Save $title to the phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val s = stats
                if (s == null) CircularProgressIndicator() else {
                    Text("${NumberFormat.getInstance().format(s.first)} songs · ${formatBytes(s.second)}")
                }
                ChoiceRow("Copy", listOf("All songs" to true, "Only new songs from now on" to false), allSongs) { allSongs = it }
                Text(
                    if (parent == null) "Next, pick a folder outside your backup Music folder (for example a new one called Music-Channels). " +
                        "The app makes a folder for each channel inside it."
                    else "The songs go into their own folder named after the channel, next to other saved channels. " +
                        "This only copies from the channel to the phone. Nothing is posted or deleted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (parent != null) start(parent) else pick.launch(null) }, enabled = !busy && stats != null) {
                Text(if (parent == null) "Choose folder" else "Start")
            }
        },
        dismissButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (parent != null) TextButton(onClick = { pick.launch(null) }, enabled = !busy) { Text("Use another folder") }
                TextButton(onClick = onClose) { Text("Cancel") }
            }
        },
    )
}
