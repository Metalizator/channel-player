package app.channelplayer.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.SaveTarget

/** Shown while several items are selected (long press an item to start): what to do with them all. */
@Composable
fun SelectionBar(vm: MainViewModel) {
    val sel by vm.selection.collectAsStateWithLifecycle()
    val (kind, keys) = sel ?: return
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { vm.clearSelection() }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.clearSelection() }) { Icon(Icons.Default.Close, "Stop selecting") }
            Text("${keys.size} selected", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (keys.size >= 2) androidx.compose.material3.TextButton(onClick = { vm.selectRange() }) { Text("Range") }
            IconButton(onClick = { vm.selectAll(kind) }) { Icon(Icons.Default.SelectAll, "Select all") }
            if (kind != "photo") IconButton(onClick = {
                if (kind == "music") {
                    val rows = vm.selectedTracks()
                    if (rows.isNotEmpty()) { vm.playFrom(rows, 0); vm.openNowPlaying.value = true }
                } else {
                    val rows = vm.selectedVideos()
                    if (rows.isNotEmpty()) vm.openVideo(context, rows.first(), rows)
                }
                vm.clearSelection()
            }) { Icon(Icons.Default.PlayArrow, "Play") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                fun item(label: String, action: () -> Unit) =
                    @Composable { DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; action() }) }
                val joined = keys.joinToString("\n")
                when (kind) {
                    "music" -> {
                        item("Play next") { vm.selectedTracks().reversed().forEach { vm.player.playNext(it) }; vm.toast.value = "${keys.size} play next"; vm.clearSelection() }()
                        item("Add to queue") { vm.selectedTracks().forEach { vm.player.addToQueue(it) }; vm.toast.value = "Added ${keys.size} to the queue"; vm.clearSelection() }()
                        item("Add to playlist…") { vm.addToPlaylistKey.value = "music" to joined; vm.clearSelection() }()
                        item("Preload (download into the app)") { vm.preloadMany(keys.toList()); vm.clearSelection() }()
                        item("Save to Music (phone)") { vm.selectedTracks().forEach { vm.saveTrack(it) }; vm.clearSelection() }()
                        item("Change cover…") {
                            val first = vm.selectedTracks().firstOrNull()
                            vm.coverFor.value = MainViewModel.CoverTarget(vm.selectedTracks().map { it.key }, first?.artist.orEmpty(), first?.displayTitle.orEmpty())
                            vm.clearSelection()
                        }()
                        item("Edit tags…") { vm.editTagsFor.value = vm.selectedTracks().map { it.key }; vm.clearSelection() }()
                    }
                    "video" -> {
                        item("Add to queue") { vm.player.addVideosToQueue(vm.selectedVideos()); vm.toast.value = "Added ${keys.size} to the queue"; vm.clearSelection() }()
                        item("Add to playlist…") { vm.addToPlaylistKey.value = "video" to joined; vm.clearSelection() }()
                        item("Preload (download into the app)") { vm.preloadMany(keys.toList()); vm.clearSelection() }()
                        item("Save to Gallery") { vm.selectedVideos().forEach { vm.saveVideo(it, SaveTarget.Gallery) }; vm.clearSelection() }()
                        item("Save to Downloads") { vm.selectedVideos().forEach { vm.saveVideo(it, SaveTarget.Downloads) }; vm.clearSelection() }()
                    }
                    else -> {
                        item("Add to playlist…") { vm.addToPlaylistKey.value = "photo" to joined; vm.clearSelection() }()
                        item("Save to Gallery") { vm.selectedPhotos().forEach { vm.savePhoto(it) }; vm.clearSelection() }()
                    }
                }
            }
        }
    }
}


/** A thin bar while this item is being preloaded; nothing otherwise. */
@Composable
fun PreloadBar(vm: MainViewModel, key: String, modifier: Modifier = Modifier) {
    val map by vm.preloadProgress.collectAsStateWithLifecycle()
    val f = map[key.removePrefix("v:")] ?: return
    if (f <= 0f) androidx.compose.material3.LinearProgressIndicator(modifier.fillMaxWidth().padding(top = 2.dp))
    else androidx.compose.material3.LinearProgressIndicator(progress = { f }, modifier = modifier.fillMaxWidth().padding(top = 2.dp))
}

/** "Preloading 3 of 10" while a batch is downloading. */
@Composable
fun PreloadCount(vm: MainViewModel, modifier: Modifier = Modifier) {
    val st by vm.preloadStatus.collectAsStateWithLifecycle()
    if (!st.active) return
    Text("Preloading ${st.done} of ${st.requested}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = modifier)
}
