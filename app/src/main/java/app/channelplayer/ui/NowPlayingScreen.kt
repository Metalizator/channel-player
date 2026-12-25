package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.channelplayer.playback.NowPlaying
import app.channelplayer.playback.QueueEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Gestures:
 * - Cover: tap = play/pause, double-tap left/right half = back/forward 10 s, swipe left/right = next/previous.
 * - Sound waves (seek bar): swipe left/right = move through the song, tap = jump there.
 * - Swipe down anywhere = close.
 * - Next/previous buttons: tap = skip, hold = fast seek.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(vm: MainViewModel, onClose: () -> Unit) {
    val now by vm.player.state.collectAsStateWithLifecycle()
    val preload by vm.preloadStatus.collectAsStateWithLifecycle()
    var queueOpen by remember { mutableStateOf(false) }
    var preloadMenu by remember { mutableStateOf(false) }

    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            if (!dragging) position = vm.player.position
            duration = vm.player.duration
            delay(250)
        }
    }

    val density = LocalDensity.current
    var dragDown by remember { mutableFloatStateOf(0f) }

    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = dragDown.coerceAtLeast(0f) }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragDown > with(density) { 120.dp.toPx() }) onClose()
                        dragDown = 0f
                    },
                    onDragCancel = { dragDown = 0f },
                ) { _, dy -> dragDown += dy }
            }
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Close") }
            Spacer(Modifier.weight(1f))
            if (now.queueSize > 0) {
                Text("${now.queueIndex + 1} / ${now.queueSize}", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(onClick = { preloadMenu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(preloadMenu, { preloadMenu = false }) {
                    DropdownMenuItem(text = { Text("Show in list") }, onClick = { preloadMenu = false; onClose() })
                    now.mediaId?.let { id ->
                        if (!now.isVideo) DropdownMenuItem(text = { Text("Add to playlist…") }, onClick = {
                            preloadMenu = false
                            vm.addToPlaylistKey.value = "music" to id
                        })
                        if (!now.isVideo) DropdownMenuItem(text = { Text("Change cover…") }, onClick = {
                            preloadMenu = false
                            vm.coverFor.value = MainViewModel.CoverTarget(listOf(id), now.artist, now.title)
                        })
                        if (!now.isVideo) DropdownMenuItem(text = { Text("Edit tags…") }, onClick = {
                            preloadMenu = false
                            vm.editTagsFor.value = listOf(id)
                        })
                        DropdownMenuItem(text = { Text("Save this track to Music") }, onClick = {
                            preloadMenu = false
                            val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(id)
                            val name = listOf(now.artist, now.title).filter { it.isNotBlank() && it != "Unknown artist" }.joinToString(" - ")
                            vm.save(chatId, messageId, app.channelplayer.data.SaveTarget.Music, name)
                        })
                    }
                    for ((label, minutes) in listOf("Off" to null, "End of this track" to 0, "15 min" to 15, "30 min" to 30, "1 hour" to 60)) {
                        DropdownMenuItem(text = { Text("Sleep timer: $label") }, onClick = {
                            preloadMenu = false
                            vm.player.setSleepTimer(minutes)
                        })
                    }
                    for (sp in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
                        DropdownMenuItem(text = { Text("Speed: ${sp}\u00D7") }, onClick = {
                            preloadMenu = false
                            vm.player.setSpeed(sp)
                        })
                    }
                    for (n in listOf(5, 10, 25, 50)) {
                        DropdownMenuItem(text = { Text("Preload next $n tracks") }, onClick = {
                            preloadMenu = false
                            vm.preloadUpcoming(n)
                        })
                    }
                }
            }
            IconButton(onClick = { queueOpen = true }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Queue") }
        }
        val sleep by vm.player.sleep.collectAsStateWithLifecycle()
        sleep?.let {
            Text("Sleep timer: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        if (preload.active) {
            Text(
                "Preloading ${preload.done} of ${preload.requested}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))

        Cover(vm, now)

        Spacer(Modifier.height(20.dp))
        Text(now.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(now.artist, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        now.error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(12.dp))

        if (duration > 0) {
            SeekWaves(
                key = now.mediaId ?: "",
                position = if (dragging) dragValue.toLong() else position,
                duration = duration,
                onScrub = { dragging = true; dragValue = it.toFloat() },
                onSeek = { target ->
                    vm.player.seekTo(target)
                    position = target
                    dragging = false
                },
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 22.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(formatDuration(if (dragging) dragValue.toLong() else position), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.weight(1f))
            Text(
                if (duration > 0) "-" + formatDuration(duration - (if (dragging) dragValue.toLong() else position)) else "--:--",
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(Modifier.height(8.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.player.toggleShuffle() }) {
                Icon(Icons.Default.Shuffle, "Shuffle", tint = if (now.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HoldToSeekButton(Icons.Default.SkipPrevious, "Previous", onTap = { vm.player.previous() }, onHoldStep = { vm.player.seekBy(-5_000) })
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(76.dp).clip(CircleShape).clickable { vm.player.playPause() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause",
                        Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            HoldToSeekButton(Icons.Default.SkipNext, "Next", onTap = { vm.player.next() }, onHoldStep = { vm.player.seekBy(5_000) })
            IconButton(onClick = { vm.player.cycleRepeat() }) {
                Icon(
                    if (now.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    "Repeat",
                    tint = if (now.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // A short pause while a song starts is normal, even from the phone, so only a longer wait is shown,
        // and "from Telegram" only when the song really is still downloading.
        val loading by produceState<String?>(null, now.isBuffering, now.mediaId) {
            value = null
            if (!now.isBuffering) return@produceState
            delay(1_000)
            value = if (now.mediaId?.let { vm.isDownloaded(it) } == true) "Loading…" else "Loading from Telegram…"
        }
        loading?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        now.mediaId?.let { PreloadBar(vm, it, Modifier.padding(horizontal = 24.dp)) }
        Spacer(Modifier.height(12.dp))
        NeighbourLine("Previous", now.previousTitle) { vm.player.previous() }
        NeighbourLine("Next", now.nextTitle) { vm.player.next() }
    }

    if (queueOpen) {
        ModalBottomSheet(onDismissRequest = { queueOpen = false }) {
            QueueSheet(vm, now)
        }
    }
}

@Composable
private fun NeighbourLine(label: String, title: String?, onClick: () -> Unit) {
    if (title == null) return
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(72.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Cover(vm: MainViewModel, now: NowPlaying) {
    val key = now.mediaId
    // Best available: cover inside the audio file, then the post's cover, then the tiny preview.
    val coverVersion by vm.coverVersion.collectAsStateWithLifecycle()
    val lastKey = remember { arrayOf<String?>(null) }
    val image by produceState<ImageBitmap?>(null, key, now.artworkData, now.artworkPath, coverVersion) {
        // A new song: drop the old picture at once, showing the small preview until the big one loads.
        if (lastKey[0] != key) {
            lastKey[0] = key
            value = key?.takeIf { !app.channelplayer.playback.isVideoKey(it) }?.let { k ->
                val (ch, m) = app.channelplayer.playback.parseMediaKey(k)
                vm.miniThumb(ch, m)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
            }
        }
        val data = now.artworkData
        val path = now.artworkPath
        val isSong = key != null && !app.channelplayer.playback.isVideoKey(key)
        if (isSong && vm.isCoverRemoved(key!!)) { value = null; return@produceState }
        val custom = if (isSong) { val (ch, m) = app.channelplayer.playback.parseMediaKey(key!!); vm.coverPath(ch, m)?.takeIf { vm.hasCustomCover(key) } } else null
        value = withContext(Dispatchers.IO) {
            custom?.let { BitmapFactory.decodeFile(it) }
                ?: data?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                ?: path?.let { BitmapFactory.decodeFile(it) }
        }?.asImageBitmap()
        if (value == null && key != null) {
            val (chatId, messageId) = app.channelplayer.playback.parseMediaKey(key)
            value = vm.coverPath(chatId, messageId)?.let { p -> withContext(Dispatchers.IO) { BitmapFactory.decodeFile(p) } }?.asImageBitmap()
                ?: vm.miniThumb(chatId, messageId)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
        }
    }

    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val density = LocalDensity.current
    var seekFlash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(seekFlash) { if (seekFlash != null) { delay(600); seekFlash = null } }

    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer {
                translationX = offset.value
                alpha = 1f - (abs(offset.value) / (size.width.coerceAtLeast(1f))).coerceIn(0f, 0.6f)
            }
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { vm.player.playPause() },
                    onDoubleTap = { p ->
                        if (p.x < size.width / 2) { vm.player.seekBy(-10_000); seekFlash = "« 10 s" }
                        else { vm.player.seekBy(10_000); seekFlash = "10 s »" }
                    },
                )
            }
            .pointerInput(Unit) {
                val threshold = with(density) { 80.dp.toPx() }
                val flingSpeed = with(density) { 600.dp.toPx() }
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                var dragX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { tracker.resetTracking(); dragX = offset.value },
                    onDragEnd = {
                        val v = offset.value
                        val speed = tracker.calculateVelocity().x
                        val w = size.width.toFloat()
                        val dir = when {
                            v < -threshold || speed < -flingSpeed -> 1
                            v > threshold || speed > flingSpeed -> -1
                            else -> 0
                        }
                        scope.launch {
                            if (dir == 0) { offset.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.8f)); return@launch }
                            // Slide the cover out, change the song, and slide the next one in from the other side.
                            offset.animateTo(-dir * w, androidx.compose.animation.core.tween(160))
                            if (dir == 1) vm.player.next() else vm.player.previous()
                            offset.snapTo(dir * w)
                            offset.animateTo(0f, androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                        }
                    },
                    onDragCancel = { scope.launch { offset.animateTo(0f) } },
                ) { change, dx ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    dragX += dx
                    val x = dragX
                    scope.launch { offset.snapTo(x) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        val retro by vm.prefs.retro.collectAsStateWithLifecycle()
        if (retro) Cassette(now.title, now.artist, now.isPlaying, b)
        else if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.MusicNote, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        seekFlash?.let {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
                Text(it, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}

/** Tap to skip; hold to seek repeatedly while pressed. */
@Composable
private fun HoldToSeekButton(icon: ImageVector, label: String, onTap: () -> Unit, onHoldStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    var held = false
                    val job: Job = scope.launch {
                        delay(400)
                        held = true
                        while (true) {
                            onHoldStep()
                            delay(200)
                        }
                    }
                    val released = tryAwaitRelease()
                    job.cancel()
                    if (released && !held) onTap()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(38.dp))
    }
}

@Composable
private fun QueueSheet(vm: MainViewModel, now: NowPlaying) {
    val queue = remember(now.queueSize, now.mediaId, now.shuffle) { vm.player.queue() }
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Up next · ${queue.size} tracks",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Box(Modifier.fillMaxWidth().height(480.dp)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(queue, key = { i, e -> "$i-${e.mediaId}" }) { i, e -> QueueRow(vm, e, current = i == 0) }
            }
            ScrollJumpButtons(listState, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun QueueRow(vm: MainViewModel, e: QueueEntry, current: Boolean) {
    Row(
        Modifier.fillMaxWidth().clickable { vm.player.jumpTo(e.index) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                e.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(e.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!current) {
            IconButton(onClick = { vm.player.removeAt(e.index) }) { Icon(Icons.Default.Close, "Remove from queue") }
        }
    }
}

/**
 * The seek bar, drawn as sound waves. Swipe left / right on it to move back / forward through the song
 * (the whole width is up to 3 minutes, so small moves are precise); tap to jump to that point.
 * The wave shape is decorative.
 */
@Composable
private fun SeekWaves(key: String, position: Long, duration: Long, onScrub: (Long) -> Unit, onSeek: (Long) -> Unit) {
    val played = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    val bars = remember(key) {
        val r = java.util.Random(key.hashCode().toLong())
        List(64) { 0.25f + r.nextFloat() * 0.75f }
    }
    var startPos by remember { mutableLongStateOf(0L) }
    var target by remember { mutableLongStateOf(0L) }
    var acc by remember { mutableFloatStateOf(0f) }
    val currentPosition by androidx.compose.runtime.rememberUpdatedState(position)
    val currentDuration by androidx.compose.runtime.rememberUpdatedState(duration)
    androidx.compose.foundation.Canvas(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .pointerInput(key) {
                detectTapGestures { o ->
                    onSeek((o.x / size.width * currentDuration).toLong().coerceIn(0L, currentDuration))
                }
            }
            .pointerInput(key) {
                detectHorizontalDragGestures(
                    onDragStart = { startPos = currentPosition; target = currentPosition; acc = 0f },
                    onDragEnd = { onSeek(target) },
                    onDragCancel = { onSeek(target) },
                ) { change, dx ->
                    change.consume()
                    acc += dx
                    val span = minOf(currentDuration, 180_000L)
                    target = (startPos + (acc / size.width * span).toLong()).coerceIn(0L, (currentDuration - 1000).coerceAtLeast(0L))
                    onScrub(target)
                }
            },
    ) {
        val n = bars.size
        val gap = size.width / n
        val barW = gap * 0.6f
        val progress = if (duration > 0) position.toFloat() / duration else 0f
        bars.forEachIndexed { i, h ->
            val x = i * gap + (gap - barW) / 2
            val bh = size.height * h
            drawRoundRect(
                color = if ((i + 0.5f) / n <= progress) played else rest,
                topLeft = androidx.compose.ui.geometry.Offset(x, (size.height - bh) / 2),
                size = androidx.compose.ui.geometry.Size(barW, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2, barW / 2),
            )
        }
    }
}


/** Retro mode: the cover becomes a cassette whose reels turn while it plays. */
@Composable
private fun Cassette(title: String, artist: String, playing: Boolean, cover: ImageBitmap?) {
    val spin = remember { Animatable(0f) }
    LaunchedEffect(playing) {
        if (playing) while (true) {
            spin.animateTo(spin.value + 360f, androidx.compose.animation.core.tween(2_400, easing = androidx.compose.animation.core.LinearEasing))
        }
    }
    val label = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF15121C)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth(0.92f).aspectRatio(1.58f)) {
            val w = size.width; val h = size.height
            val r = androidx.compose.ui.geometry.CornerRadius(w * 0.04f)
            drawRoundRect(androidx.compose.ui.graphics.Color(0xFF2B2833), cornerRadius = r)
            drawRoundRect(androidx.compose.ui.graphics.Color(0xFF3D3947), topLeft = androidx.compose.ui.geometry.Offset(w * 0.03f, h * 0.04f),
                size = androidx.compose.ui.geometry.Size(w * 0.94f, h * 0.62f), cornerRadius = r)
            // Label stripe
            drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(label, label.copy(alpha = 0.6f))),
                topLeft = androidx.compose.ui.geometry.Offset(w * 0.06f, h * 0.08f), size = androidx.compose.ui.geometry.Size(w * 0.88f, h * 0.13f))
            // Window
            drawRoundRect(androidx.compose.ui.graphics.Color(0xFF0E0C12), topLeft = androidx.compose.ui.geometry.Offset(w * 0.24f, h * 0.28f),
                size = androidx.compose.ui.geometry.Size(w * 0.52f, h * 0.3f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(h * 0.15f))
            // Reels
            for (cx in listOf(w * 0.33f, w * 0.67f)) {
                val c = androidx.compose.ui.geometry.Offset(cx, h * 0.43f)
                drawCircle(androidx.compose.ui.graphics.Color(0xFF6E5A3C), radius = h * 0.13f, center = c)
                drawCircle(androidx.compose.ui.graphics.Color(0xFFEDE7DA), radius = h * 0.075f, center = c)
                rotate(spin.value, pivot = c) {
                    for (k in 0 until 6) {
                        rotate(k * 60f, pivot = c) {
                            drawRect(androidx.compose.ui.graphics.Color(0xFF2B2833), topLeft = androidx.compose.ui.geometry.Offset(c.x - h * 0.008f, c.y - h * 0.07f),
                                size = androidx.compose.ui.geometry.Size(h * 0.016f, h * 0.035f))
                        }
                    }
                }
            }
            // Bottom trapezoid with screw holes
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.2f, h); lineTo(w * 0.26f, h * 0.76f); lineTo(w * 0.74f, h * 0.76f); lineTo(w * 0.8f, h); close()
            }
            drawPath(path, androidx.compose.ui.graphics.Color(0xFF221F29))
            for (x in listOf(0.33f, 0.45f, 0.55f, 0.67f)) drawCircle(androidx.compose.ui.graphics.Color(0xFF0E0C12), radius = h * 0.022f, center = androidx.compose.ui.geometry.Offset(w * x, h * 0.9f))
        }
        Column(Modifier.fillMaxWidth(0.8f).padding(bottom = 150.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(listOf(artist, title).filter { it.isNotBlank() }.joinToString(" – "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelLarge)
        }
    }
}
