package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.VideoRow
import app.channelplayer.data.SaveTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import kotlinx.coroutines.flow.first

@Composable
fun VideosScreen(vm: MainViewModel, gridState: androidx.compose.foundation.lazy.grid.LazyGridState) {
    val videos by vm.videos.collectAsStateWithLifecycle()
    val resume by vm.continueWatching.collectAsStateWithLifecycle()
    val query by vm.videoQuery.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val filter by vm.channelFilter.collectAsStateWithLifecycle()

    val counts by vm.videoCounts.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableIntStateOf(vm.prefs.viewMode("videos")) }
    // When you swipe to another video in the player, the grid behind it follows along,
    // so closing the player lands you on the last video you watched.
    val now by vm.player.state.collectAsStateWithLifecycle()
    // "Show in list" from the player: find the video, clearing the search or filter if they hide it.
    val showInList by vm.player.showInList.collectAsStateWithLifecycle()
    LaunchedEffect(showInList) {
        val id = showInList ?: return@LaunchedEffect
        var list = videos
        var i = list.indexOfFirst { "v:" + it.key == id }
        if (i < 0 && (query.isNotBlank() || filter != 0L)) {
            vm.videoQuery.value = ""; vm.channelFilter.value = 0L
            list = kotlinx.coroutines.withTimeoutOrNull(3_000) { vm.videos.first { l -> l.any { "v:" + it.key == id } } } ?: list
            i = list.indexOfFirst { "v:" + it.key == id }
        }
        if (i >= 0) {
            val before = if (vm.continueWatching.value.isNotEmpty() && vm.videoQuery.value.isBlank()) 2 else 0
            gridState.reveal(before + i)
        }
        vm.player.showInList.value = null
    }
    var lastSeen by remember { mutableStateOf(now.mediaId) }
    LaunchedEffect(now.mediaId) {
        val id = now.mediaId ?: return@LaunchedEffect
        // Only follow changes made while this tab is open, so opening the tab keeps your place.
        if (id == lastSeen || !now.isVideo) return@LaunchedEffect
        lastSeen = id
        val i = videos.indexOfFirst { "v:" + it.key == id || it.key == id }
        if (i < 0) return@LaunchedEffect
        val before = if (resume.isNotEmpty() && query.isBlank()) 2 else 0
        gridState.reveal(before + i)
    }
    val fmt = NumberFormat.getInstance()
    val selected = channels.firstOrNull { it.chatId == filter }
    val countText = when {
        query.isNotBlank() -> "${fmt.format(videos.size)} results" + (selected?.let { " in ${it.title}" } ?: "")
        selected != null -> "${fmt.format(videos.size)} videos in ${selected.title}"
        else -> "${fmt.format(videos.size)} videos"
    }
    Column(Modifier.fillMaxSize()) {
        // Fixed header: search stays visible while the grid scrolls.
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Spacer(Modifier.weight(1f))
                Text(countText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ViewModeButton(mode) { mode = it; vm.prefs.setViewMode("videos", it) }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { vm.videoQuery.value = it },
                placeholder = { Text("Search videos or paste a post link") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { vm.videoQuery.value = "" }) { Icon(Icons.Default.Close, "Clear") }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PlaylistBar(vm, "video", "All videos", "videos")
            if (vm.videoPlaylist.collectAsStateWithLifecycle().value == null) ChannelDropdown(vm, counts, counts.values.sum())
        }
    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        columns = when (mode) {
            0 -> GridCells.Adaptive(minSize = 160.dp)
            1 -> GridCells.Adaptive(minSize = 320.dp)
            else -> GridCells.Adaptive(minSize = 360.dp)
        },
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
        state = gridState,
    ) {
        if (resume.isNotEmpty() && query.isBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("Continue watching", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(resume, key = { "r" + it.key }) { v -> VideoCard(vm, v, resume, Modifier.width(200.dp)) }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Text("All videos", style = MaterialTheme.typography.titleMedium) }
        }
        if (videos.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "No videos yet. Videos from your channels appear here once the scan reaches them.",
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
        }
        items(videos, key = { it.key }) { v -> VideoCard(vm, v, videos, Modifier, asRow = mode == 2, playing = now.mediaId == "v:" + v.key) }
        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(72.dp)) }
    }
    ScrollJumpButtons(gridState, Modifier.align(Alignment.CenterEnd))
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoCard(vm: MainViewModel, v: VideoRow, list: List<VideoRow>, modifier: Modifier, asRow: Boolean = false, playing: Boolean = false) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val thumb by produceState<ImageBitmap?>(null, v.key) {
        value = withContext(Dispatchers.IO) {
            vm.videoMiniThumb(v.chatId, v.messageId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }?.asImageBitmap()
        val path = vm.videoThumbPath(v.chatId, v.messageId)
        if (path != null) {
            withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }?.let { value = it.asImageBitmap() }
        }
    }
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(
            m
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                // The video that's playing gets a colored frame, so it's easy to spot.
                .then(if (playing) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val t = thumb
            if (t != null) Image(t, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Icon(Icons.Default.Movie, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (v.durationSec > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                ) {
                    Text(
                        formatDuration(v.durationSec * 1000L),
                        style = MaterialTheme.typography.labelSmall,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            PreloadBar(vm, v.key, Modifier.align(Alignment.TopCenter))
            if (v.positionMs > 0 && v.progress > 0f) {
                LinearProgressIndicator(
                    progress = { v.progress },
                    modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(3.dp),
                )
            }
        }
    }
    val sel by vm.selection.collectAsStateWithLifecycle()
    val selecting = sel?.first == "video"
    val selBg = if (selecting && v.key in sel!!.second) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else androidx.compose.ui.graphics.Color.Transparent
    Box(modifier) {
        if (asRow) {
            Row(
                Modifier.fillMaxWidth().background(selBg).combinedClickable(onClick = { if (selecting) vm.toggleSelect("video", v.key) else vm.openVideo(context, v, list) }, onLongClick = { vm.toggleSelect("video", v.key) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                picture(Modifier.width(150.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(v.displayTitle, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(v.date * 1000L)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else Column(Modifier.background(selBg).combinedClickable(onClick = { if (selecting) vm.toggleSelect("video", v.key) else vm.openVideo(context, v, list) }, onLongClick = { vm.toggleSelect("video", v.key) })) {
            picture(Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Text(
                v.displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (!selecting) androidx.compose.material3.IconButton(
            onClick = { menu = true },
            modifier = Modifier.align(Alignment.TopEnd).then(Modifier.size(36.dp)),
        ) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.Default.MoreVert, "More",
                tint = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f), androidx.compose.foundation.shape.CircleShape).padding(2.dp),
            )
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Play") }, onClick = { menu = false; vm.openVideo(context, v, list) })
            DropdownMenuItem(text = { Text("Play sound only (like a song)") }, onClick = { menu = false; vm.playVideoAudioOnly(v) })
            DropdownMenuItem(text = { Text("Preload (download now)") }, onClick = { menu = false; vm.preloadVideo(v) })
            DropdownMenuItem(text = { Text("Save to Gallery") }, onClick = { menu = false; vm.saveVideo(v, SaveTarget.Gallery) })
            DropdownMenuItem(text = { Text("Save to Downloads") }, onClick = { menu = false; vm.saveVideo(v, SaveTarget.Downloads) })
            DropdownMenuItem(text = { Text("Add to playlist…") }, onClick = { menu = false; vm.addToPlaylistKey.value = "video" to v.key })
            vm.videoPlaylist.value?.let { pl ->
                DropdownMenuItem(text = { Text("Remove from this playlist") }, onClick = { menu = false; vm.removeFromPlaylist("video", pl, v.key) })
            }
        }
    }
}
