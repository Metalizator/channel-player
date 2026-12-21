package app.channelplayer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The first section: folder sync status and controls, and quick access to the sync channel's songs. */
@Composable
fun SyncScreen(vm: MainViewModel) {
    vm.syncSettingsChanged.collectAsStateWithLifecycle().value
    val status by vm.syncStatus.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val library by vm.syncLibrary.collectAsStateWithLifecycle()
    val now by vm.player.state.collectAsStateWithLifecycle()
    val prefs = vm.prefs
    val chosen = channels.firstOrNull { it.chatId == prefs.syncChat }
    var showSettings by rememberSaveable { mutableStateOf(prefs.syncFolder == null || chosen == null) }
    // One value per tag; all set filters apply together.
    var fArtist by rememberSaveable { mutableStateOf("") }
    var fAlbum by rememberSaveable { mutableStateOf("") }
    var fGenre by rememberSaveable { mutableStateOf("") }
    var fYear by rememberSaveable { mutableStateOf("") }
    var sortBy by rememberSaveable { mutableStateOf("added") }
    var picking by rememberSaveable { mutableStateOf("") }

    fun valueOf(t: app.channelplayer.data.TaggedTrack, by: String): String = when (by) {
        "artist" -> t.artist
        "album" -> t.album.orEmpty()
        "genre" -> t.genre.orEmpty()
        "year" -> t.year.orEmpty()
        else -> ""
    }.ifBlank { "Unknown" }
    fun current(by: String) = when (by) { "artist" -> fArtist; "album" -> fAlbum; "genre" -> fGenre; else -> fYear }
    fun set(by: String, v: String) { when (by) { "artist" -> fArtist = v; "album" -> fAlbum = v; "genre" -> fGenre = v; else -> fYear = v } }
    val tags = listOf("artist", "album", "genre", "year")
    fun matches(t: app.channelplayer.data.TaggedTrack, except: String?) =
        tags.all { by -> by == except || current(by).isEmpty() || valueOf(t, by) == current(by) }

    val shown = remember(library, fArtist, fAlbum, fGenre, fYear, sortBy) {
        val list = library.filter { matches(it, null) }
        val unknownLast = { v: String? -> v.isNullOrBlank() }
        when (sortBy) {
            "title" -> list.sortedBy { it.title.lowercase() }
            "artist" -> list.sortedWith(compareBy({ it.artist.isBlank() }, { it.artist.lowercase() }, { it.album.orEmpty().lowercase() }, { it.title.lowercase() }))
            "album" -> list.sortedWith(compareBy({ unknownLast(it.album) }, { it.album.orEmpty().lowercase() }, { it.title.lowercase() }))
            "year" -> list.sortedWith(compareBy({ unknownLast(it.year) }, { it.year.orEmpty() }, { it.album.orEmpty().lowercase() }))
            "genre" -> list.sortedWith(compareBy({ unknownLast(it.genre) }, { it.genre.orEmpty().lowercase() }, { it.artist.lowercase() }))
            else -> list
        }
    }
    if (picking.isNotEmpty()) {
        val by = picking
        val values = remember(library, by, fArtist, fAlbum, fGenre, fYear) {
            library.filter { matches(it, by) }.groupingBy { valueOf(it, by) }.eachCount().entries
                .sortedWith(compareBy({ it.key == "Unknown" }, { it.key.lowercase() }))
                .map { it.key to it.value }
        }
        FilterPicker(by.replaceFirstChar { it.uppercase() }, values, onPick = { set(by, it); picking = "" }, onClose = { picking = "" })
    }
    val rows = remember(shown) { shown.map { it.toRow() } }
    val listState = rememberLazyListState()

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(
                        "Status",
                        "Keeps a folder on this phone and one channel in step. New songs in the folder are posted to the channel, " +
                            "and new songs in the channel are downloaded into the folder. Nothing is ever deleted on either side. " +
                            "If a file with the same name is on both sides, the phone's file is kept.\n\n" +
                            "Pause lets the files being copied finish, then stops until you tap Resume. Progress is saved after " +
                            "every file.\n\nAlbum, genre and year come from the tags inside the phone's copies of your songs.",
                    )
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when {
                                        status.running -> "Syncing"
                                        prefs.syncPaused -> "Paused"
                                        else -> "Idle"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                if (status.running) {
                                    Text(formatSpeed(status.speed), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                                    Spacer(Modifier.size(8.dp))
                                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                }
                            }
                            if (status.message.isNotBlank()) Text(status.message, style = MaterialTheme.typography.bodyMedium)
                            val ready = prefs.syncFolder != null && chosen != null
                            when {
                                status.running -> OutlinedButton(onClick = { vm.pauseSync() }, enabled = !status.stopping, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (status.stopping) "Pausing…" else "Pause")
                                }
                                prefs.syncPaused -> Button(onClick = { vm.resumeSync() }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("Resume") }
                                else -> Button(onClick = { vm.syncNow() }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("Sync now") }
                            }
                        }
                    }
                    TextButtonRow(if (showSettings) "Hide sync settings" else "Sync settings", showSettings) { showSettings = !showSettings }
                    if (showSettings) SyncSettings(vm, chosen?.title)
                    HorizontalDivider()
                    Text(
                        if (chosen == null) "Choose a channel to see its songs here" else "Songs in ${vm.channelName(chosen)} · ${shown.size}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (library.isNotEmpty()) {
                        tags.forEach { by ->
                            ChoiceButton(
                                by.replaceFirstChar { it.uppercase() },
                                current(by).ifEmpty { "All" },
                            ) { picking = by }
                        }
                        if (tags.any { current(it).isNotEmpty() }) {
                            OutlinedButton(onClick = { tags.forEach { set(it, "") } }, modifier = Modifier.fillMaxWidth()) { Text("Clear all filters") }
                        }
                        ChoiceRow(
                            "Sort by",
                            listOf("Newest first" to "added", "Title" to "title", "Artist" to "artist", "Album" to "album", "Year" to "year", "Genre" to "genre"),
                            sortBy,
                        ) { sortBy = it }
                        Button(onClick = { vm.player.shuffleAll(rows) }, enabled = rows.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Shuffle, null); Spacer(Modifier.size(8.dp)); Text("Shuffle these")
                        }
                    }
                }
            }
            itemsIndexed(rows, key = { _, t -> "s" + t.key }) { i, t ->
                TrackItem(vm, t, playing = now.mediaId == t.key, onClick = { vm.playFrom(rows, i) })
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        ScrollJumpButtons(listState, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun TextButtonRow(label: String, open: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(label)
        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
}

@Composable
private fun SyncSettings(vm: MainViewModel, channelTitle: String?) {
    val prefs = vm.prefs
    val channels by vm.channels.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setSyncFolder(uri)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ChoiceRow("Folder", listOf((vm.syncFolderName() ?: "Choose…") to 0, "Choose a folder…" to 1), 0) { if (it == 1) pickFolder.launch(null) }
        ChoiceRow(
            "Channel",
            (if (channelTitle == null) listOf("Choose…" to 0L) else emptyList()) + channels.map { it.title to it.chatId },
            prefs.syncChat.takeIf { c -> channels.any { it.chatId == c } } ?: 0L,
        ) { if (it != 0L) vm.setSyncChat(it) }
        ChoiceRow(
            "Copy to the phone",
            listOf("New posts" to 1, "Everything" to 2, "Nothing" to 0),
            prefs.syncDownloadMode,
        ) { vm.setSyncDownloadMode(it) }
        CheckRow("Only on Wi-Fi", prefs.syncWifiOnly) { vm.setSyncWifiOnly(it) }
        CheckRow("Sync automatically (about every hour)", prefs.syncEnabled, enabled = prefs.syncFolder != null && channelTitle != null) {
            vm.setSyncEnabled(it)
        }
        DeletionSyncOptions(vm)
        OutlinedButton(onClick = { vm.findDuplicates() }, enabled = channelTitle != null, modifier = Modifier.fillMaxWidth()) { Text("Find duplicates") }
        val busy by vm.missingBusy.collectAsStateWithLifecycle()
        OutlinedButton(onClick = { vm.findMissing() }, enabled = channelTitle != null && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Comparing…" else "Missing from channel")
        }
    }
    DuplicatesDialog(vm, channelTitle)
    MissingDialog(vm)
}

@Composable
private fun DuplicatesDialog(vm: MainViewModel, channelTitle: String?) {
    val dups by vm.duplicates.collectAsStateWithLifecycle()
    val list = dups ?: return
    val extra = list.sumOf { it.extra.size }
    AlertDialog(
        onDismissRequest = { vm.duplicates.value = null },
        title = { Text(if (list.isEmpty()) "No duplicates" else "$extra duplicate posts") },
        text = {
            if (list.isEmpty()) Text("Every song in ${channelTitle ?: "the channel"} is there only once.")
            else Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Same file name and size. Deleting keeps the oldest post of each and removes the rest from the channel " +
                        "for everyone. This can't be undone.",
                    style = MaterialTheme.typography.bodySmall,
                )
                list.forEach { Text("• ${it.name} ×${it.extra.size + 1}", style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            if (list.isEmpty()) TextButton(onClick = { vm.duplicates.value = null }) { Text("Close") }
            else TextButton(onClick = { vm.deleteDuplicates() }) { Text("Delete $extra copies") }
        },
        dismissButton = { if (list.isNotEmpty()) TextButton(onClick = { vm.duplicates.value = null }) { Text("Cancel") } },
    )
}

fun formatSpeed(bytesPerSec: Long): String = when {
    bytesPerSec <= 0 -> "—"
    bytesPerSec >= 1L shl 20 -> "%.1f MB/s".format(bytesPerSec / (1L shl 20).toDouble())
    else -> "${bytesPerSec / 1024} KB/s"
}

/** A row like ChoiceRow, but opens a searchable list instead of a short menu. */
@Composable
private fun ChoiceButton(label: String, value: String, onClick: () -> Unit) {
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
private fun FilterPicker(title: String, values: List<Pair<String, Int>>, onPick: (String) -> Unit, onClose: () -> Unit) {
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

/** Lists every song in the folder that isn't a post of its own in the channel, grouped by reason. */
@Composable
private fun MissingDialog(vm: MainViewModel) {
    val report by vm.missing.collectAsStateWithLifecycle()
    val r = report ?: return
    val groups = listOf(
        "Not uploaded yet (the next sync posts them; if they stay here, the upload failed)" to r.notUploaded,
        "In hidden folders or hidden files (names starting with a dot), skipped by sync" to r.hidden,
        "Other file types sync doesn't treat as music" to r.otherFormats,
        "CUE sheets (Poweramp counts each track inside the big file; the channel has the file once)" to r.cueSheets,
        "Exact copies of a song already posted (one post covers them)" to r.sharedPosts,
    ).filter { it.second.isNotEmpty() }
    AlertDialog(
        onDismissRequest = { vm.missing.value = null },
        title = { Text("Folder vs channel") },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                item {
                    Text("Songs in the folder: ${r.folderSongs}\nSongs in the channel: ${r.channelSongs}", style = MaterialTheme.typography.bodyMedium)
                    if (groups.isEmpty()) Text("Every song in the folder has its own post.", Modifier.padding(top = 8.dp))
                }
                groups.forEach { (title, paths) ->
                    item {
                        Text("$title · ${paths.size}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    }
                    items(paths.take(300), key = { title.take(8) + it }) { p ->
                        Text(p, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                    }
                    if (paths.size > 300) item { Text("…and ${paths.size - 300} more", style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.missing.value = null }) { Text("Close") } },
    )
}
