package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.CustomCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val webImages = android.util.LruCache<String, ImageBitmap>(80)

/** A picture from the internet (cover search results). */
@Composable
private fun WebImage(url: String, modifier: Modifier) {
    val img by produceState(webImages.get(url), url) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
            }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }?.also { webImages.put(url, it) }
    }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val b = img
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

/**
 * Change one song's cover: search freely (e.g. "U2 Surrender War") and tap a result, pick a picture
 * from the phone, remove the cover, or go back to the song's own. Only the app is changed.
 */
@Composable
fun ChangeCoverDialog(vm: MainViewModel) {
    val target by vm.coverFor.collectAsStateWithLifecycle()
    val (key, artist, title) = target ?: return
    val close = { vm.coverFor.value = null }
    var term by remember(key) { mutableStateOf(listOf(artist, title).filter { it.isNotBlank() && it != "Unknown artist" }.joinToString(" ")) }
    var results by remember(key) { mutableStateOf<List<CustomCovers.Found>?>(null) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var searching by remember(key) { mutableStateOf(false) }
    var searchNo by remember(key) { mutableStateOf(0) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { vm.setCoverFromPhone(key, uri); close() }
    }
    LaunchedEffect(key, searchNo) {
        if (term.isBlank()) return@LaunchedEffect
        searching = true; error = null
        vm.searchCovers(term).onSuccess { results = it }.onFailure { error = "Couldn't search. Check the internet connection." }
        searching = false
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Change cover") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = term, onValueChange = { term = it }, singleLine = true,
                    label = { Text("Search, e.g. artist, song, album") },
                    trailingIcon = { IconButton(onClick = { searchNo++ }) { Icon(Icons.Default.Search, "Search") } },
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { searchNo++ }),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    searching -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    results?.isEmpty() == true -> Text("Nothing found. Try fewer or other words, like the album name.", style = MaterialTheme.typography.bodySmall)
                }
                results?.takeIf { it.isNotEmpty() }?.let { list ->
                    Text("Tap a cover to use it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyVerticalGrid(GridCells.Fixed(3), Modifier.heightIn(max = 340.dp)) {
                        items(list, key = { it.bigUrl }) { f ->
                            Column(Modifier.padding(3.dp).clickable { vm.setCoverFromUrl(key, f.bigUrl); close() }) {
                                WebImage(f.smallUrl, Modifier.fillMaxWidth().aspectRatio(1f))
                                Text(f.album.ifBlank { f.title }, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(f.artist, f.year).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Icon(Icons.Default.Image, null); Text(" From phone")
                    }
                }
                Text(
                    "The cover changes only in this app. Your song files and channel posts stay as they are.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
        dismissButton = {
            Row {
                if (vm.hasCustomCover(key)) TextButton(onClick = { vm.resetCover(key); close() }) { Text("Use own") }
                if (!vm.isCoverRemoved(key)) TextButton(onClick = { vm.removeCover(key); close() }) { Text("Remove") }
            }
        },
    )
}

/**
 * Finds covers online for the shown songs that have none. Only close matches (same artist and
 * title) are listed, and nothing is used until the user reviews the list and taps Use.
 */
@Composable
fun CoverFinderDialog(vm: MainViewModel, onClose: () -> Unit) {
    val st by vm.coverFind.collectAsStateWithLifecycle()
    val missing by produceState<Int?>(null) { value = vm.missingCoverRows().size }
    val unticked = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Find missing covers") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st.running) {
                    Text("Searching ${st.checked} of ${st.total} songs… You can close this; it keeps going while the app is open.", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { if (st.total == 0) 0f else st.checked.toFloat() / st.total }, modifier = Modifier.fillMaxWidth())
                } else {
                    Text(
                        when (val m = missing) {
                            null -> "Counting songs without a cover…"
                            0 -> "Every song shown in Music has a cover (songs without an artist are skipped)."
                            else -> "$m of the songs shown in Music have no cover. The search checks about 18 songs a minute, so filter Music first to do a smaller set."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                st.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (st.found.isNotEmpty()) {
                    Text("Found ${st.found.size}. Untick any that look wrong:", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(st.found, key = { it.first.key }) { (t, f) ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = t.key !in unticked, onCheckedChange = { on -> if (on) unticked.remove(t.key) else unticked.add(t.key) })
                                WebImage(f.smallUrl, Modifier.size(48.dp))
                                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                                    Text("${t.displayArtist} – ${t.displayTitle}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(f.album, f.year).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                Text("Covers are used only in this app. Files and posts are never changed.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            when {
                st.found.isNotEmpty() -> TextButton(onClick = {
                    vm.applyFoundCovers(st.found.map { it.first.key }.filter { it !in unticked }.toSet()); unticked.clear()
                }) { Text("Use ticked covers") }
                st.running -> TextButton(onClick = { vm.stopFindingCovers() }) { Text("Stop") }
                else -> TextButton(onClick = { vm.findMissingCovers() }, enabled = (missing ?: 0) > 0) { Text("Start") }
            }
        },
        dismissButton = {
            Row {
                if (st.running && st.found.isNotEmpty()) TextButton(onClick = { vm.stopFindingCovers() }) { Text("Stop") }
                if (!st.running && st.found.isNotEmpty()) TextButton(onClick = { vm.dropFoundCovers() }) { Text("Discard") }
                TextButton(onClick = onClose) { Text("Close") }
            }
        },
    )
}
