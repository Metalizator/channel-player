package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.VideoRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat

@Composable
fun VideosScreen(vm: MainViewModel) {
    val videos by vm.videos.collectAsStateWithLifecycle()
    val resume by vm.continueWatching.collectAsStateWithLifecycle()
    val query by vm.videoQuery.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val filter by vm.channelFilter.collectAsStateWithLifecycle()

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Videos", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "${NumberFormat.getInstance().format(videos.size)} videos",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { vm.videoQuery.value = it },
                    placeholder = { Text("Search videos") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { vm.videoQuery.value = "" }) { Icon(Icons.Default.Close, "Clear") }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (channels.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(filter == 0L, { vm.channelFilter.value = 0 }, { Text("All") }) }
                        items(channels, key = { it.chatId }) { ch ->
                            FilterChip(filter == ch.chatId, { vm.channelFilter.value = ch.chatId }, { Text(ch.title, maxLines = 1) })
                        }
                    }
                }
            }
        }
        if (resume.isNotEmpty() && query.isBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text("Continue watching", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(resume, key = { "r" + it.key }) { v -> VideoCard(vm, v, Modifier.width(200.dp)) }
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
        items(videos, key = { it.key }) { v -> VideoCard(vm, v, Modifier) }
        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(72.dp)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoCard(vm: MainViewModel, v: VideoRow, modifier: Modifier) {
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
    Box(modifier) {
        Column(Modifier.combinedClickable(onClick = { vm.openVideo(context, v) }, onLongClick = { menu = true })) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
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
                if (v.positionMs > 0 && v.progress > 0f) {
                    LinearProgressIndicator(
                        progress = { v.progress },
                        modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(3.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(v.displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("Play") }, onClick = { menu = false; vm.openVideo(context, v) })
            DropdownMenuItem(text = { Text("Play sound only (like a song)") }, onClick = { menu = false; vm.playVideoAudioOnly(v) })
            DropdownMenuItem(text = { Text("Preload (download now)") }, onClick = { menu = false; vm.preloadVideo(v) })
        }
    }
}
