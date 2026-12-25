package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.PhotoRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

@Composable
fun PhotosScreen(vm: MainViewModel, gridState: LazyGridState, onOpen: (Int) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val query by vm.photoQuery.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val filter by vm.channelFilter.collectAsStateWithLifecycle()
    val counts by vm.photoCounts.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableIntStateOf(vm.prefs.viewMode("photos")) }
    val fmt = NumberFormat.getInstance()
    val selected = channels.firstOrNull { it.chatId == filter }
    val countText = when {
        query.isNotBlank() -> "${fmt.format(photos.size)} results"
        selected != null -> "${fmt.format(photos.size)} photos in ${selected.title}"
        else -> "${fmt.format(photos.size)} photos"
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Spacer(Modifier.weight(1f))
                Text(countText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ViewModeButton(mode) { mode = it; vm.prefs.setViewMode("photos", it) }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { vm.photoQuery.value = it },
                placeholder = { Text("Search captions or paste a post link") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { vm.photoQuery.value = "" }) { Icon(Icons.Default.Close, "Clear") }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            PlaylistBar(vm, "photo", "All photos", "photos")
            if (vm.photoPlaylist.collectAsStateWithLifecycle().value == null) ChannelDropdown(vm, counts, counts.values.sum())
        }
        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = when (mode) {
                    0 -> GridCells.Adaptive(minSize = 110.dp)
                    1 -> GridCells.Adaptive(minSize = 320.dp)
                    else -> GridCells.Adaptive(minSize = 360.dp)
                },
                state = gridState,
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(if (mode == 0) 4.dp else 8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (photos.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("No photos yet. Photos from your channels appear here once the scan reaches them.", Modifier.padding(16.dp))
                    }
                }
                itemsIndexed(photos, key = { _, p -> p.key }) { i, p ->
                    when (mode) {
                        0 -> PhotoThumb(vm, p, Modifier.aspectRatio(1f)) { onOpen(i) }
                        1 -> Column {
                            // Large: the whole photo at its own shape, caption underneath.
                            val ratio = if (p.width > 0 && p.height > 0) (p.width.toFloat() / p.height).coerceIn(0.5f, 2.5f) else 1f
                            PhotoThumb(vm, p, Modifier.fillMaxWidth().aspectRatio(ratio), maxSide = 1280, crop = false) { onOpen(i) }
                            if (p.caption.isNotBlank()) Text(
                                p.caption, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp),
                            )
                        }
                        else -> Row(Modifier.fillMaxWidth().clickable { onOpen(i) }, verticalAlignment = Alignment.CenterVertically) {
                            PhotoThumb(vm, p, Modifier.width(110.dp).aspectRatio(1f)) { onOpen(i) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.caption.ifBlank { "No caption" }, maxLines = 5, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (p.caption.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.date * 1000L)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(72.dp)) }
            }
            ScrollJumpButtons(gridState, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PhotoThumb(vm: MainViewModel, p: PhotoRow, modifier: Modifier, maxSide: Int = 400, crop: Boolean = true, onClick: () -> Unit) {
    val sel by vm.selection.collectAsStateWithLifecycle()
    val selecting = sel?.first == "photo"
    val selected = selecting && p.key in sel!!.second
    val image by produceState<ImageBitmap?>(null, p.key, maxSide) {
        value = withContext(Dispatchers.IO) {
            vm.photoMiniThumb(p.chatId, p.messageId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }?.asImageBitmap()
        vm.photoPath(p.chatId, p.messageId, full = maxSide > 400)?.let { path ->
            withContext(Dispatchers.IO) { decodeSampled(path, maxSide) }?.let { value = it.asImageBitmap() }
        }
    }
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier)
            .combinedClickable(
                onClick = { if (selecting) vm.toggleSelect("photo", p.key) else onClick() },
                onLongClick = { vm.toggleSelect("photo", p.key) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        if (b != null) Image(b, null, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Decodes an image no larger than about [maxSide] pixels, to save memory. */
fun decodeSampled(path: String, maxSide: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}

/**
 * Full-screen photo viewer.
 * Swipe sideways for the next or previous photo; pinch or double-tap to zoom, drag to move around
 * while zoomed; tap to show or hide the buttons. Buttons: rotate, slideshow, save to Pictures,
 * share, open the post in Telegram, and details.
 */
@Composable
fun PhotoViewer(vm: MainViewModel, startIndex: Int, onClose: (lastIndex: Int) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val context = LocalContext.current
    if (photos.isEmpty()) { onClose(0); return }
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, photos.size - 1)) { photos.size }
    BackHandler { onClose(pager.currentPage) }
    var chrome by remember { mutableStateOf(true) }
    var slideshow by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    val rotations = remember { mutableMapOf<String, Int>() }
    var rotationTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(slideshow) {
        while (slideshow) {
            delay(3_000)
            if (pager.currentPage < photos.size - 1) pager.animateScrollToPage(pager.currentPage + 1) else slideshow = false
        }
    }

    val current = photos.getOrNull(pager.currentPage)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, beyondViewportPageCount = 1, key = { photos[it].key }, modifier = Modifier.fillMaxSize()) { page ->
            val p = photos[page]
            val rotation = remember(rotationTick, p.key) { rotations[p.key] ?: 0 }
            ZoomablePhoto(vm, p, rotation, onTap = { chrome = !chrome })
        }
        if (chrome && current != null) {
            Row(
                Modifier.fillMaxWidth().background(Color(0x99000000)).safeDrawingPadding().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { onClose(pager.currentPage) }) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                Text("${pager.currentPage + 1} / ${photos.size}", color = Color.White, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
                IconButton(onClick = { rotations[current.key] = ((rotations[current.key] ?: 0) + 90) % 360; rotationTick++ }) {
                    Icon(Icons.Default.RotateRight, "Rotate", tint = Color.White)
                }
                IconButton(onClick = { slideshow = !slideshow; if (slideshow) chrome = false }) {
                    Icon(if (slideshow) Icons.Default.Pause else Icons.Default.PlayArrow, "Slideshow", tint = Color.White)
                }
                IconButton(onClick = { vm.savePhoto(current) }) { Icon(Icons.Default.Download, "Save to Pictures", tint = Color.White) }
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Default.MoreVert, "More", tint = Color.White) }
                    androidx.compose.material3.DropdownMenu(more, { more = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Show in list") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.ViewList, null) },
                            onClick = { more = false; onClose(pager.currentPage) },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Share") }, leadingIcon = { Icon(Icons.Default.Share, null) },
                            onClick = { more = false; vm.share(context, current.chatId, current.messageId, "photo", "image/*") },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Open in Telegram") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) },
                            onClick = { more = false; vm.openInTelegram(context, current.chatId, current.messageId) },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Details") }, leadingIcon = { Icon(Icons.Default.Info, null) },
                            onClick = { more = false; info = true },
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Add to playlist…") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                            onClick = { more = false; vm.addToPlaylistKey.value = "photo" to current.key },
                        )
                        vm.photoPlaylist.value?.let { pl ->
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("Remove from this playlist") }, leadingIcon = { Icon(Icons.Default.Close, null) },
                                onClick = { more = false; vm.removeFromPlaylist("photo", pl, current.key) },
                            )
                        }
                    }
                }
            }
            if (current.caption.isNotBlank()) {
                Text(
                    current.caption,
                    color = Color.White,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color(0x99000000))
                        .safeDrawingPadding()
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }

    if (info && current != null) {
        val channel = channels.firstOrNull { it.chatId == current.chatId }?.title ?: ""
        val fmt = NumberFormat.getInstance()
        AlertDialog(
            onDismissRequest = { info = false },
            title = { Text("Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Channel: $channel")
                    Text("Posted: " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(current.date * 1000L)))
                    if (current.width > 0) Text("Size: ${current.width} × ${current.height}")
                    if (current.sizeBytes > 0) Text("File: ${fmt.format(current.sizeBytes / 1024)} KB")
                }
            },
            confirmButton = { TextButton(onClick = { info = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun ZoomablePhoto(vm: MainViewModel, p: PhotoRow, rotation: Int, onTap: () -> Unit) {
    // 0 = loading, 1 = full picture shown, 2 = couldn't load (tap the message to try again).
    var status by remember(p.key) { mutableIntStateOf(0) }
    var attempt by remember(p.key) { mutableIntStateOf(0) }
    val image by produceState<ImageBitmap?>(null, p.key, attempt) {
        status = 0
        if (value == null) value = withContext(Dispatchers.IO) {
            vm.photoMiniThumb(p.chatId, p.messageId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }?.asImageBitmap()
        val full = vm.photoPath(p.chatId, p.messageId, full = true)?.let { path ->
            withContext(Dispatchers.IO) { decodeSampled(path, 2560) }
        }
        if (full != null) { value = full.asImageBitmap(); status = 1; return@produceState }
        // The full size didn't come through; show the smaller version if there is one.
        vm.photoPath(p.chatId, p.messageId, full = false)?.let { path ->
            withContext(Dispatchers.IO) { decodeSampled(path, 2560) }
        }?.let { value = it.asImageBitmap() }
        status = 2
    }

    var scale by remember(p.key) { mutableFloatStateOf(1f) }
    val zoomScope = androidx.compose.runtime.rememberCoroutineScope()
    var offset by remember(p.key) { mutableStateOf(Offset.Zero) }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(p.key) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        // Glide to the new zoom instead of jumping.
                        val fromScale = scale
                        val fromOffset = offset
                        val toScale: Float
                        val toOffset: Offset
                        if (scale > 1f) {
                            toScale = 1f; toOffset = Offset.Zero
                        } else {
                            toScale = 2.5f
                            val center = Offset(size.width / 2f, size.height / 2f)
                            toOffset = (center - tap) * 1.5f
                        }
                        zoomScope.launch {
                            androidx.compose.animation.core.animate(
                                0f, 1f,
                                animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                            ) { f, _ ->
                                scale = fromScale + (toScale - fromScale) * f
                                offset = fromOffset + (toOffset - fromOffset) * f
                            }
                        }
                    },
                )
            }
            .pointerInput(p.key) {
                // Pinch to zoom; drag to move while zoomed. At normal size, one-finger swipes go to the pager.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val multi = event.changes.size > 1
                        if (multi || scale > 1f) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            val maxX = size.width * (scale - 1) / 2
                            val maxY = size.height * (scale - 1) / 2
                            offset = if (scale <= 1f) Offset.Zero
                            else Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        if (b != null) {
            Image(
                b, p.caption,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offset.x; translationY = offset.y
                    rotationZ = rotation.toFloat()
                },
            )
        }
        when (status) {
            0 -> CircularProgressIndicator(color = Color.White)
            2 -> TextButton(
                onClick = { attempt++ },
                modifier = Modifier.background(Color(0x99000000), MaterialTheme.shapes.small),
            ) { Text("Couldn't load the full photo. Tap to retry", color = Color.White) }
        }
    }
}
