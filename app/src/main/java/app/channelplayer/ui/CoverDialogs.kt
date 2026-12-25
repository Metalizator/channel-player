package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Switch
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.CustomCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val webImages = android.util.LruCache<String, ImageBitmap>(80)

/** A picture from the internet (cover search results). */
@Composable
fun WebImage(url: String, modifier: Modifier) {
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
 * Covers shown big after a long press: swipe left and right between them, and tap Select at the
 * bottom to use the one on screen.
 */
@Composable
fun BigCovers(
    covers: List<CustomCovers.Found>,
    start: Int,
    selectLabel: String = "Select",
    caption: (Int) -> String = { i -> covers[i].let { f -> listOf(f.album, f.artist, f.year).filter { it.isNotBlank() }.joinToString(" · ") } },
    onSelect: (Int) -> Unit,
    onClose: () -> Unit,
) {
    if (covers.isEmpty()) return
    val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = start.coerceIn(0, covers.lastIndex)) { covers.size }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.94f)).padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            androidx.compose.foundation.pager.HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { i ->
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    WebImage(covers[i].bigUrl, Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(caption(i), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                }
            }
            Text("${pager.currentPage + 1} of ${covers.size} · swipe for more", color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("Back", color = androidx.compose.ui.graphics.Color.White) }
                androidx.compose.material3.Button(onClick = { onSelect(pager.currentPage) }, modifier = Modifier.weight(1f)) { Text(selectLabel) }
            }
        }
    }
}

/** "Also save into the song in Telegram", on by default (the user chose Telegram for covers and tags). */
@Composable
fun TelegramSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Also save into the songs in Telegram", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Each song is uploaded again into its own post. The post keeps its place and link, and your phone's files stay as they are.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(on, onChange)
    }
}

private fun sureLabel(sure: Int) = when (sure) { 2 -> "Sure"; 1 -> "Likely"; else -> "Check this" }

/**
 * Change the cover of one song (or of its whole album, or of several selected songs): search
 * freely, pick a picture from the phone, remove it, or go back to the song's own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChangeCoverDialog(vm: MainViewModel) {
    val target by vm.coverFor.collectAsStateWithLifecycle()
    val t = target ?: return
    val first = t.keys.first()
    val close = { vm.coverFor.value = null }
    val tag by produceState<app.channelplayer.data.TagEntity?>(null, first) { value = vm.tagOf(first) }
    val albumKeys by produceState(listOf(first), first) { value = vm.albumKeys(first) }
    var wholeAlbum by remember(first) { mutableStateOf(false) }
    var toTelegram by remember(first) { mutableStateOf(true) }
    val artist = t.artist.takeIf { it.isNotBlank() && it != "Unknown artist" }.orEmpty()
    var term by remember(first) { mutableStateOf(listOf(artist, t.title).filter { it.isNotBlank() }.joinToString(" ")) }
    var results by remember(first) { mutableStateOf<List<CustomCovers.Found>?>(null) }
    var error by remember(first) { mutableStateOf<String?>(null) }
    var searching by remember(first) { mutableStateOf(false) }
    var searchNo by remember(first) { mutableStateOf(0) }
    var big by remember { mutableStateOf(-1) }
    val keys = when {
        t.keys.size > 1 -> t.keys
        wholeAlbum -> albumKeys
        else -> t.keys
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { vm.setCoverFromPhone(keys, uri, toTelegram); close() }
    }
    LaunchedEffect(first, searchNo) {
        if (term.isBlank()) return@LaunchedEffect
        searching = true; error = null
        vm.searchCovers(term).onSuccess { results = it }.onFailure { error = "Couldn't search. Check the internet connection." }
        searching = false
    }
    val found = results.orEmpty()
    if (big >= 0 && found.isNotEmpty()) BigCovers(found, big, onSelect = { i -> vm.setCoverFromUrl(keys, found[i].bigUrl, toTelegram); big = -1; close() }, onClose = { big = -1 })
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (t.keys.size > 1) "Change cover of ${t.keys.size} songs" else "Change cover") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The song's own tags, to search by them when the automatic match was wrong.
                if (t.keys.size == 1) {
                    val g = tag
                    Text(
                        listOf("Artist" to artist, "Title" to t.title, "Album" to g?.album.orEmpty(), "Year" to g?.year.orEmpty(), "Genre" to g?.genre.orEmpty())
                            .joinToString("\n") { (k, v) -> "$k: ${v.ifBlank { "–" }}" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!g?.album.isNullOrBlank()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { term = "$artist ${g!!.album}".trim(); searchNo++ }) { Text("Search artist + album", maxLines = 1) }
                    }
                }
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
                    Text("Tap a cover to use it · hold to see it big", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyVerticalGrid(GridCells.Fixed(3), Modifier.height(320.dp)) {
                        items(list.size, key = { list[it].bigUrl }) { idx ->
                            val f = list[idx]
                            Column(Modifier.padding(3.dp).combinedClickable(onClick = { vm.setCoverFromUrl(keys, f.bigUrl, toTelegram); close() }, onLongClick = { big = idx })) {
                                WebImage(f.smallUrl, Modifier.fillMaxWidth().aspectRatio(1f))
                                Text(f.album.ifBlank { f.title }, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(f.artist, f.year).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (t.keys.size == 1) {
                    if (albumKeys.size > 1) ChoiceRow(
                        "Use for",
                        listOf("This song" to false, "Whole album (${albumKeys.size} songs)" to true),
                        wholeAlbum,
                    ) { wholeAlbum = it }
                    else if (tag?.album.isNullOrBlank()) Text(
                        "\"Whole album\" needs the album tag. Add it with Edit tags.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Icon(Icons.Default.Image, null); Text(" From phone")
                }
                TelegramSwitch(toTelegram) { toTelegram = it }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
        dismissButton = {
            Row {
                if (keys.any { vm.hasCustomCover(it) }) TextButton(onClick = { vm.resetCover(keys); close() }) { Text("Use own") }
                TextButton(onClick = { vm.removeCover(keys, toTelegram); close() }) { Text("Remove") }
            }
        },
    )
}

/**
 * Finds covers online for the shown songs that have none. Nothing is used until the search has
 * ended (or is stopped) and the list is reviewed; doubtful matches come first and start unticked.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CoverFinderDialog(vm: MainViewModel, onClose: () -> Unit) {
    val st by vm.coverFind.collectAsStateWithLifecycle()
    val tags by vm.tagsByKey.collectAsStateWithLifecycle()
    val missing by produceState<Int?>(null) { value = vm.missingCoverRows().size }
    val ticked = remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var toTelegram by remember { mutableStateOf(true) }
    var big by remember { mutableStateOf(-1) }
    fun isTicked(key: String, sure: Int) = ticked.value[key] ?: (sure > 0)
    if (big >= 0 && big < st.found.size) BigCovers(
        st.found.map { it.second }, big,
        selectLabel = "Tick this one",
        caption = { i -> st.found[i].let { (t, f) -> "${t.displayArtist} – ${t.displayTitle}\n" + listOf(f.album, f.year).filter { it.isNotBlank() }.joinToString(" · ") } },
        onSelect = { i -> ticked.value = ticked.value + (st.found[i].first.key to true); big = -1 },
        onClose = { big = -1 },
    )
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Find missing covers") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st.running) {
                    Text("Searching ${st.checked} of ${st.total} songs… You can close this; it keeps going while the app is open. You'll review the covers when it's done.", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { if (st.total == 0) 0f else st.checked.toFloat() / st.total }, modifier = Modifier.fillMaxWidth())
                } else if (st.found.isEmpty()) {
                    Text(
                        when (val m = missing) {
                            null -> "Counting songs without a cover…"
                            0 -> "Every song shown in Music has a cover."
                            else -> "$m of the songs shown in Music have no cover. The search checks about 10–15 songs a minute, so filter Music first to do a smaller set."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                st.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (st.found.isNotEmpty()) {
                    Text(
                        if (st.running) "Found ${st.found.size} so far." else "Found ${st.found.size}. Untick any that look wrong · hold a cover to see it big:",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(st.found.size, key = { st.found[it].first.key }) { idx ->
                            val (t, f) = st.found[idx]
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = isTicked(t.key, f.sure),
                                    onCheckedChange = { on -> ticked.value = ticked.value + (t.key to on) },
                                    enabled = !st.running,
                                )
                                Box(Modifier.combinedClickable(onClick = { ticked.value = ticked.value + (t.key to !isTicked(t.key, f.sure)) }, onLongClick = { big = idx })) {
                                    WebImage(f.smallUrl, Modifier.size(56.dp))
                                }
                                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                                    Text("${t.displayArtist} – ${t.displayTitle}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOf(f.album, f.year).filter { it.isNotBlank() }.joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    val own = tags[t.key]?.album.orEmpty()
                                    Text(
                                        sureLabel(f.sure) + (if (f.why.isNotBlank()) " · ${f.why}" else "") + (if (own.isNotBlank()) " · your album tag: $own" else ""),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (f.sure == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (!st.running) TelegramSwitch(toTelegram) { toTelegram = it }
                }
            }
        },
        confirmButton = {
            when {
                st.running -> TextButton(onClick = { vm.stopFindingCovers() }) { Text("Stop") }
                st.found.isNotEmpty() -> TextButton(onClick = {
                    vm.applyFoundCovers(st.found.filter { isTicked(it.first.key, it.second.sure) }.map { it.first.key }.toSet(), toTelegram)
                    ticked.value = emptyMap()
                }) { Text("Use ticked covers") }
                else -> TextButton(onClick = { vm.findMissingCovers() }, enabled = (missing ?: 0) > 0) { Text("Start") }
            }
        },
        dismissButton = {
            Row {
                if (!st.running && st.found.isNotEmpty()) TextButton(onClick = { vm.dropFoundCovers(); ticked.value = emptyMap() }) { Text("Discard") }
                TextButton(onClick = onClose) { Text("Close") }
            }
        },
    )
}

/**
 * Edit tags of one song, or of several selected songs at once (fields left empty stay as they
 * are). "Suggest clean-up" fills in tidied tags for review before anything is saved.
 */
@Composable
fun EditTagsDialog(vm: MainViewModel) {
    val keys by vm.editTagsFor.collectAsStateWithLifecycle()
    val list = keys ?: return
    val close = { vm.editTagsFor.value = null }
    val current by produceState<List<MainViewModel.SongTags>?>(null, list) { value = vm.songTags(list) }
    val cur = current
    var toTelegram by remember(list) { mutableStateOf(true) }
    // One song: its fields. Several: shared fields (empty = keep) plus per-song clean-ups.
    var title by remember(cur) { mutableStateOf(cur?.singleOrNull()?.title.orEmpty()) }
    var artist by remember(cur) { mutableStateOf(cur?.let { c -> c.map { it.artist }.distinct().singleOrNull() }.orEmpty()) }
    var album by remember(cur) { mutableStateOf(cur?.let { c -> c.map { it.album }.distinct().singleOrNull() }.orEmpty()) }
    var year by remember(cur) { mutableStateOf(cur?.let { c -> c.map { it.year }.distinct().singleOrNull() }.orEmpty()) }
    var genre by remember(cur) { mutableStateOf(cur?.let { c -> c.map { it.genre }.distinct().singleOrNull() }.orEmpty()) }
    var cleaned by remember(cur) { mutableStateOf<List<MainViewModel.SongTags>?>(null) }
    val single = list.size == 1
    fun result(): List<MainViewModel.SongTags> {
        val base = cleaned ?: cur.orEmpty()
        return base.map { t ->
            if (single) t.copy(title = title.trim(), artist = artist.trim(), album = album.trim(), year = year.trim(), genre = genre.trim())
            else t.copy(
                artist = artist.trim().ifEmpty { t.artist }, album = album.trim().ifEmpty { t.album },
                year = year.trim().ifEmpty { t.year }, genre = genre.trim().ifEmpty { t.genre },
            )
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (single) "Edit tags" else "Edit tags of ${list.size} songs") },
        text = {
            if (cur == null) { CircularProgressIndicator(); return@AlertDialog }
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (single) cur.firstOrNull()?.let { Text(it.fileName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (single) OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(artist, { artist = it }, label = { Text("Artist") }, placeholder = { if (!single) Text("Keep each song's") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(album, { album = it }, label = { Text("Album") }, placeholder = { if (!single) Text("Keep each song's") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(year, { year = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Year") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(genre, { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.weight(2f))
                }
                OutlinedButton(onClick = {
                    val s = cur.map { vm.suggestTags(it) }
                    if (single) s.first().let { title = it.title; artist = it.artist; album = it.album; year = it.year; genre = it.genre }
                    cleaned = s
                }, modifier = Modifier.fillMaxWidth()) { Text("Suggest clean-up") }
                // Review: what changes, song by song.
                val changes = result().zip(cur).filter { (n, o) -> n != o }
                if (cleaned != null || !single) {
                    if (changes.isEmpty()) Text("Nothing to change.", style = MaterialTheme.typography.bodySmall)
                    else {
                        Text("Changes to review (${changes.size}):", style = MaterialTheme.typography.labelMedium)
                        changes.take(60).forEach { (n, o) ->
                            Text(
                                listOf("title" to (o.title to n.title), "artist" to (o.artist to n.artist), "album" to (o.album to n.album), "year" to (o.year to n.year), "genre" to (o.genre to n.genre))
                                    .filter { it.second.first != it.second.second }
                                    .joinToString("\n") { (k, v) -> "$k: ${v.first.ifBlank { "–" }} → ${v.second.ifBlank { "–" }}" },
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)).padding(6.dp),
                            )
                        }
                        if (changes.size > 60) Text("…and ${changes.size - 60} more", style = MaterialTheme.typography.labelSmall)
                    }
                }
                TelegramSwitch(toTelegram) { toTelegram = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val c = cur ?: return@TextButton
                vm.saveTags(result().zip(c).filter { (n, o) -> n != o }.map { it.first }, toTelegram)
                close()
            }, enabled = cur != null) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** Progress of putting songs back into Telegram, shown in Music. */
@Composable
fun TelegramWriteBar(vm: MainViewModel) {
    val st by vm.writeState.collectAsStateWithLifecycle()
    if (st.total == 0) return
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (st.running) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                if (st.running) "Saving into Telegram: ${st.done} of ${st.total}" else "Saved into Telegram: ${st.done - st.appOnly - st.failed.size} of ${st.total}",
                style = MaterialTheme.typography.bodySmall,
            )
            val extra = listOfNotNull(
                st.current.takeIf { st.running && it.isNotBlank() },
                "${st.appOnly} kept in the app only".takeIf { st.appOnly > 0 },
                st.failed.lastOrNull()?.let { "${st.failed.size} failed · $it" },
            )
            if (extra.isNotEmpty()) Text(extra.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (st.running) TextButton(onClick = { vm.stopTelegramWrites() }) { Text("Stop") }
        else TextButton(onClick = { vm.dismissWriteState() }) { Text("OK") }
    }
}
