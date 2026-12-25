package app.channelplayer.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.Animatable
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import kotlinx.coroutines.flow.debounce
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.channelplayer.data.ChannelEntity
import app.channelplayer.data.TrackRow
import java.text.NumberFormat
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

@Composable
fun MainScreen(vm: MainViewModel) {
    // The app opens on Sync.
    var tab by rememberSaveable { mutableIntStateOf(TAB_SYNC) }
    var nowPlayingOpen by rememberSaveable { mutableStateOf(false) }
    val openFull by vm.openNowPlaying.collectAsStateWithLifecycle()
    LaunchedEffect(openFull) { if (openFull) { nowPlayingOpen = true; vm.openNowPlaying.value = false } }
    var photoViewerIndex by rememberSaveable { mutableIntStateOf(-1) }
    val now by vm.player.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    AddToPlaylistDialog(vm)

    // Lists live here, not inside each tab, so switching tabs keeps their scroll position.
    // The position is also saved, so the lists reopen where you left them after a restart.
    val libraryListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val videosGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
    val photosGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val videos by vm.videos.collectAsStateWithLifecycle()
    val photos by vm.photos.collectAsStateWithLifecycle()
    RememberScroll(vm, "library", tracks.isNotEmpty(), { libraryListState.firstVisibleItemIndex to libraryListState.firstVisibleItemScrollOffset }) { i, o ->
        libraryListState.scrollToItem(i, o)
    }
    RememberScroll(vm, "videos", videos.isNotEmpty(), { videosGridState.firstVisibleItemIndex to videosGridState.firstVisibleItemScrollOffset }) { i, o ->
        videosGridState.scrollToItem(i, o)
    }
    RememberScroll(vm, "photos", photos.isNotEmpty(), { photosGridState.firstVisibleItemIndex to photosGridState.firstVisibleItemScrollOffset }) { i, o ->
        photosGridState.scrollToItem(i, o)
    }

    // After the photo viewer closes, the grid follows to the photo you swiped to.
    var revealPhoto by remember { mutableIntStateOf(-1) }
    LaunchedEffect(revealPhoto) {
        if (revealPhoto >= 0) { photosGridState.reveal(revealPhoto); revealPhoto = -1 }
    }
    // After Now Playing closes, the music list follows to the track that is playing.
    var revealTrack by remember { mutableStateOf(false) }
    val channelsForOffset by vm.channels.collectAsStateWithLifecycle()
    LaunchedEffect(revealTrack) {
        if (!revealTrack) return@LaunchedEffect
        var list = tracks
        var i = list.indexOfFirst { it.key == now.mediaId }
        if (i < 0 && now.mediaId != null && !now.isVideo && (vm.query.value.isNotBlank() || vm.channelFilter.value != 0L || vm.playlist.value != null)) {
            // The track is hidden by the search, channel filter or playlist: clear them so it can be shown.
            vm.query.value = ""; vm.channelFilter.value = 0L; vm.playlist.value = null
            list = kotlinx.coroutines.withTimeoutOrNull(3_000) { vm.tracks.first { l -> l.any { it.key == now.mediaId } } } ?: list
            i = list.indexOfFirst { it.key == now.mediaId }
        }
        if (i >= 0) {
            // The list starts with scan progress rows (and an empty-state row), then the tracks.
            val before = channelsForOffset.count { !it.scanComplete } + if (channelsForOffset.isEmpty()) 1 else 0
            libraryListState.reveal(before + i)
        }
        revealTrack = false
    }

    PinnedPostsDialog(vm)
    ChangeCoverDialog(vm)
    EditTagsDialog(vm)
    AskHideDialog(vm)
    val chList by vm.channels.collectAsStateWithLifecycle()
    LaunchedEffect(tab) { vm.clearSelection() }
    val linkTab by vm.openTab.collectAsStateWithLifecycle()
    LaunchedEffect(linkTab) { linkTab?.let { tab = it; vm.openTab.value = null } }

    val showVideoInList by vm.player.showInList.collectAsStateWithLifecycle()
    LaunchedEffect(showVideoInList) { if (showVideoInList != null) tab = 3 }

    if (photoViewerIndex >= 0) {
        PhotoViewer(vm, photoViewerIndex, onClose = { last -> photoViewerIndex = -1; revealPhoto = last })
        return
    }

    if (nowPlayingOpen) {
        BackHandler { nowPlayingOpen = false; revealTrack = true }
        NowPlayingScreen(vm, onClose = { nowPlayingOpen = false; revealTrack = true })
        return
    }

    val drawer = rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val activity = context as? android.app.Activity
    fun go(t: Int) { tab = t; scope.launch { drawer.close() } }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

    // Long-press the mini player (or the mini video) to find what's playing in its list.
    val findInList = {
        val id = now.mediaId
        if (id != null) {
            if (now.isVideo) vm.player.showInList.value = id
            else { tab = 0; revealTrack = true }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        // Opened with ☰; swiping only closes it, so sideways swipes in lists and the player keep working.
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceVariant) {
                DrawerHeader(vm) { face -> go(when (face) { 0 -> 0; 1 -> 3; else -> 4 }) }
                val speed by vm.syncStatus.collectAsStateWithLifecycle()
                DrawerItem("Sync", Icons.Default.Sync, tab == TAB_SYNC, badge = if (speed.running) formatSpeed(speed.speed) else null) { go(TAB_SYNC) }
                DrawerItem("Music", Icons.Default.LibraryMusic, tab == 0) { go(0) }
                DrawerItem("Videos", Icons.Default.Movie, tab == 3) { go(3) }
                DrawerItem("Photos", Icons.Default.Image, tab == 4) { go(4) }
                DrawerItem("Pinned posts", Icons.Default.PushPin, false) {
                    chList.let { list ->
                        val pick = list.firstOrNull { it.chatId == vm.channelFilter.value } ?: list.firstOrNull()
                        if (pick != null) vm.pinnedFor.value = pick.chatId else vm.toast.value = "Add a channel first"
                    }
                    scope.launch { drawer.close() }
                }
                DrawerItem("Channels", Icons.Default.Tag, tab == 1) { go(1) }
                DrawerItem("Settings", Icons.Default.Settings, tab == 2) { go(2) }
                androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (vm.prefs.appLock) DrawerItem("Lock now", Icons.Default.Lock, false) {
                    scope.launch { drawer.close() }
                    activity?.let { AppLock.lockNow(it) }
                }
                val hiding by vm.prefs.hiding.collectAsStateWithLifecycle()
                var askPin by remember { mutableStateOf(false) }
                if (askPin) PinDialog(vm, "Show hidden channels", onOk = { askPin = false; vm.stopHiding() }, onClose = { askPin = false })
                DrawerItem(
                    if (hiding) "Show hidden channels" else "Hidden mode",
                    if (hiding) Icons.Default.Visibility else Icons.Default.VisibilityOff, false,
                ) {
                    when {
                        hiding -> askPin = true
                        !vm.hasHiddenPin -> { vm.toast.value = "Set up hidden mode in Settings first"; go(2) }
                        else -> { vm.startHiding(); scope.launch { drawer.close() } }
                    }
                }
                DrawerItem("Exit", Icons.Default.PowerSettingsNew, false) { activity?.let { vm.exitApp(it) } }
                Spacer(Modifier.weight(1f))
                val upd by vm.updateState.collectAsStateWithLifecycle()
                var showUpdate by remember { mutableStateOf(false) }
                val available = upd as? app.channelplayer.data.UpdateState.Available
                DrawerItem(
                    "Check for updates", Icons.Default.SystemUpdate, false,
                    badge = when (upd) {
                        is app.channelplayer.data.UpdateState.Available -> "New"
                        is app.channelplayer.data.UpdateState.Checking -> "…"
                        is app.channelplayer.data.UpdateState.Downloading -> "↓"
                        else -> null
                    },
                ) { if (available != null) showUpdate = true else vm.checkForUpdates() }
                if (showUpdate && available != null) androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showUpdate = false },
                    title = { Text("Version 0.1.${available.update.build} is ready") },
                    text = { Text(available.update.notes.ifBlank { "Improvements and fixes." }) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = { showUpdate = false; vm.installUpdate(available.update) }) { Text("Update") } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { showUpdate = false }) { Text("Later") } },
                )
                Spacer(Modifier.height(12.dp))
            }
        },
    ) {
        Scaffold(
            topBar = {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { scope.launch { drawer.open() } }) {
                        Icon(Icons.Default.Menu, "Menu", tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        when (tab) { TAB_SYNC -> "Sync"; 0 -> "Music"; 1 -> "Channels"; 3 -> "Videos"; 4 -> "Photos"; else -> "Settings" },
                        style = MaterialTheme.typography.titleLarge.copy(
                            shadow = androidx.compose.ui.graphics.Shadow(MaterialTheme.colorScheme.primary, blurRadius = 18f),
                        ),
                    )
                }
            },
            bottomBar = {
                Column(Modifier.navigationBarsPadding()) {
                    if (now.mediaId != null) MiniPlayer(vm, onOpen = {
                        if (now.isVideo) context.startActivity(android.content.Intent(context, VideoActivity::class.java))
                        else nowPlayingOpen = true
                    }, onFind = findInList)
                }
            },
        ) { padding ->
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    SelectionBar(vm)
                    UpdateBanner(vm)
                    when (tab) {
                        TAB_SYNC -> SyncScreen(vm)
                        0 -> LibraryScreen(vm, libraryListState, onGoToChannels = { tab = 1 }, onOpenSync = { tab = TAB_SYNC })
                        1 -> ChannelsScreen(vm)
                        3 -> VideosScreen(vm, videosGridState)
                        4 -> PhotosScreen(vm, photosGridState, onOpen = { photoViewerIndex = it })
                        else -> SettingsScreen(vm)
                    }
                }
                // The small video floats above the lists: drag it anywhere, pinch to resize.
                MiniVideo(vm, onFind = findInList, areaWidth = maxWidth, areaHeight = maxHeight, modifier = Modifier.align(Alignment.BottomEnd))
            }
        }
    }
}

private const val TAB_SYNC = 5

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerHeader(vm: MainViewModel, onLand: (Int) -> Unit) {
    var taps by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf(false) }
    var changelog by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    if (stats) StatsDialog(vm) { stats = false }
    if (changelog) ChangelogDialog(vm) { changelog = false }
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)),
                ),
            )
            .statusBarsPadding()
            .padding(20.dp),
    ) {
        RevolvingLogo(64.dp, onLand = onLand)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("TG Media Player ", style = MaterialTheme.typography.titleLarge)
            Text(
                "(0.1.${vm.currentBuild})",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 2.dp).combinedClickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        if (++taps >= 7) {
                            taps = 0
                            val on = !vm.prefs.retro.value
                            vm.prefs.setRetro(on)
                            vm.toast.value = if (on) "📼 Retro mode on" else "Retro mode off"
                        }
                    },
                    onLongClick = {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        stats = true
                    },
                ),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("by Metalizator", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { changelog = true }) { Text("Changelog") }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun DrawerItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, badge: String? = null, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(label) },
        icon = { Icon(icon, null) },
        selected = selected,
        onClick = onClick,
        badge = badge?.let { { Text(it, style = MaterialTheme.typography.labelSmall) } },
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

@Composable
private fun LibraryScreen(vm: MainViewModel, listState: LazyListState, onGoToChannels: () -> Unit, onOpenSync: () -> Unit) {
    val tracks by vm.tracks.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val filter by vm.channelFilter.collectAsStateWithLifecycle()
    val total by vm.trackCount.collectAsStateWithLifecycle()
    val now by vm.player.state.collectAsStateWithLifecycle()

    val fmt = NumberFormat.getInstance()
    val selected = channels.firstOrNull { it.chatId == filter }
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val countText = when {
        playlist != null -> "${fmt.format(tracks.size)} songs"
        query.isNotBlank() -> "${fmt.format(tracks.size)} results" + (selected?.let { " in ${it.title}" } ?: "")
        selected != null -> "${fmt.format(tracks.size)} tracks in ${selected.title}"
        else -> "${fmt.format(total)} tracks in ${channels.size} channels"
    }

    Column(Modifier.fillMaxSize()) {
        // The header stays in place while the list scrolls, so search is always at hand.
        Surface(tonalElevation = 0.dp) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaylistBar(vm, "music", "All songs", "songs")
                Text(countText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    placeholder = { Text("Search title, artist, file name or post link") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Default.Close, "Clear") }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (playlist == null) ChannelDropdown(vm, channels.associate { it.chatId to it.trackCount }, total)
                MusicFilterButton(vm)
                TelegramWriteBar(vm)
                PreloadCount(vm)
                val copies by vm.phoneCopies.collectAsStateWithLifecycle()
                val hintOff by vm.phoneHintOff.collectAsStateWithLifecycle()
                vm.syncSettingsChanged.collectAsStateWithLifecycle().value
                when {
                    filter == 0L || playlist != null -> {}
                    filter == vm.prefs.syncChat -> SyncBar(vm, onOpenSync)
                    filter !in copies && filter !in hintOff -> PhoneHint(vm, filter)
                }
            }
        }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(channels.filter { !it.scanComplete }, key = { "scan" + it.chatId }) { ScanProgress(it) }

            if (channels.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No channels yet. Add the channels you want to play from.")
                        Spacer(Modifier.height(12.dp))
                        androidx.compose.material3.Button(onClick = onGoToChannels) { Text("Choose channels") }
                    }
                }
            }

            itemsIndexed(tracks, key = { _, t -> t.key }) { index, t ->
                TrackItem(vm, t, playing = now.mediaId == t.key, onClick = { vm.playFrom(tracks, index); vm.openNowPlaying.value = true })
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        if (tracks.isNotEmpty()) {
            ExtendedFloatingActionButton(
                onClick = { vm.shuffleVisible(tracks) },
                icon = { Icon(Icons.Default.Shuffle, null) },
                text = { Text(if (query.isBlank() && filter == 0L && playlist == null) "Shuffle all" else "Shuffle these") },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
        ScrollJumpButtons(listState, Modifier.align(Alignment.CenterEnd))
    }
    }
}

@Composable
fun ScanProgress(ch: ChannelEntity) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        // Phases after music only add new kinds of media; the music list is already complete then.
        val what = when (ch.phase) {
            0 -> "Scanning music"
            1 -> "Scanning files"
            2 -> "Adding videos (one-time)"
            else -> "Adding photos (one-time)"
        }
        val fmt = NumberFormat.getInstance()
        Text(
            "$what in ${ch.title}: ${fmt.format(ch.processed)}" +
                (if (ch.phaseTotal > 0) " of ${fmt.format(ch.phaseTotal)}" else "") +
                (if (ch.phase >= 2) " · music ready (${fmt.format(ch.trackCount)} tracks)" else " · ${fmt.format(ch.trackCount)} tracks found"),
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(4.dp))
        if (ch.phaseTotal > 0) {
            LinearProgressIndicator(
                progress = { (ch.processed.toFloat() / ch.phaseTotal).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackItem(vm: MainViewModel, t: TrackRow, playing: Boolean, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var selectMenu by remember { mutableStateOf(false) }
    val sel by vm.selection.collectAsStateWithLifecycle()
    val selecting = sel?.first == "music"
    val selected = selecting && t.key in sel!!.second
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent)
                .combinedClickable(
                    onClick = { if (selecting) vm.toggleSelect("music", t.key) else onClick() },
                    onLongClick = { vm.toggleSelect("music", t.key) },
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumb(vm, t, Modifier.size(48.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    t.displayTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    t.displayArtist + if (t.durationSec > 0) " · " + formatDuration(t.durationSec * 1000L) else "",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PreloadBar(vm, t.key)
            }
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
        }
        DropdownMenu(selectMenu, { selectMenu = false }, modifier = Modifier.align(Alignment.TopEnd)) {
            val tag = vm.tagsByKey.collectAsStateWithLifecycle().value[t.key]
            DropdownMenuItem(text = { Text("Just this song") }, onClick = { selectMenu = false; vm.toggleSelect("music", t.key) })
            if (!tag?.album.isNullOrBlank()) DropdownMenuItem(text = { Text("Whole album: ${tag!!.album}") }, onClick = { selectMenu = false; vm.selectLike(t, "album") })
            if (t.artist.isNotBlank()) DropdownMenuItem(text = { Text("Everything by ${t.artist}") }, onClick = { selectMenu = false; vm.selectLike(t, "artist") })
            if (!tag?.genre.isNullOrBlank()) DropdownMenuItem(text = { Text("Same genre: ${tag!!.genre}") }, onClick = { selectMenu = false; vm.selectLike(t, "genre") })
            if (!tag?.year.isNullOrBlank()) DropdownMenuItem(text = { Text("Same year: ${tag!!.year}") }, onClick = { selectMenu = false; vm.selectLike(t, "year") })
        }
        DropdownMenu(menu, { menu = false }, modifier = Modifier.align(Alignment.TopEnd)) {
            DropdownMenuItem(text = { Text("Play next") }, onClick = { menu = false; vm.player.playNext(t); vm.toast.value = "Plays next" })
            DropdownMenuItem(text = { Text("Add to queue") }, onClick = { menu = false; vm.player.addToQueue(t); vm.toast.value = "Added to queue" })
            DropdownMenuItem(text = { Text("Preload (download now)") }, onClick = { menu = false; vm.preload(t) })
            DropdownMenuItem(text = { Text("Save to Music") }, onClick = { menu = false; vm.saveTrack(t) })
            DropdownMenuItem(text = { Text("Add to playlist…") }, onClick = { menu = false; vm.addToPlaylistKey.value = "music" to t.key })
            DropdownMenuItem(text = { Text("Change cover…") }, onClick = { menu = false; vm.coverFor.value = MainViewModel.CoverTarget(listOf(t.key), t.artist, t.displayTitle) })
            DropdownMenuItem(text = { Text("Edit tags…") }, onClick = { menu = false; vm.editTagsFor.value = listOf(t.key) })
            DropdownMenuItem(text = { Text("Select…") }, onClick = { menu = false; selectMenu = true })
            vm.playlist.value?.let { pl ->
                DropdownMenuItem(text = { Text("Remove from this playlist") }, onClick = { menu = false; vm.removeFromPlaylist("music", pl, t.key) })
            }
        }
    }
}

@Composable
fun Thumb(vm: MainViewModel, t: TrackRow, modifier: Modifier) {
    val coverVersion by vm.coverVersion.collectAsStateWithLifecycle()
    val bitmap by produceState<ImageBitmap?>(null, t.key, coverVersion) {
        value = vm.miniThumb(t)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        if (b != null) {
            Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun MiniPlayer(vm: MainViewModel, onOpen: () -> Unit, onFind: () -> Unit) {
    val now by vm.player.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val density = LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                onFind()
            })
            .pointerInput(Unit) {
                val threshold = with(density) { 72.dp.toPx() }
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val v = offset.value
                        scope.launch {
                            if (v < -threshold) vm.player.next() else if (v > threshold) vm.player.previous()
                            offset.animateTo(0f)
                        }
                    },
                    onDragCancel = { scope.launch { offset.animateTo(0f) } },
                ) { change, dx ->
                    change.consume()
                    scope.launch { offset.snapTo(offset.value + dx) }
                }
            },
    ) {
        Row(
            Modifier.graphicsLayer { translationX = offset.value }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniCover(vm, now, Modifier.size(44.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                now.mediaId?.let { PreloadBar(vm, it) }
                PreloadCount(vm)
                Text(
                    now.error ?: now.nextTitle?.let { "Next: $it" } ?: now.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (now.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { vm.player.playPause() }) {
                Icon(if (now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause")
            }
            IconButton(onClick = { vm.player.next() }, enabled = now.hasNext) {
                Icon(Icons.Default.SkipNext, "Next")
            }
            IconButton(onClick = { vm.player.close() }) {
                Icon(Icons.Default.Close, "Close player")
            }
        }
    }
}

@Composable
private fun MiniCover(vm: MainViewModel, now: app.channelplayer.playback.NowPlaying, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, now.mediaId, now.artworkData, now.artworkPath) {
        val data = now.artworkData
        val path = now.artworkPath
        val key = now.mediaId
        value = withContext(Dispatchers.IO) {
            data?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                ?: path?.let { BitmapFactory.decodeFile(it) }
                ?: key?.let { k -> app.channelplayer.playback.parseMediaKey(k).let { (c, m) -> if (app.channelplayer.playback.isVideoKey(k)) vm.videoMiniThumb(c, m) else vm.miniThumb(c, m) } }
                    ?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }?.asImageBitmap()
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val b = image
        if (b != null) Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

@Composable
private fun UpdateBanner(vm: MainViewModel) {
    val state by vm.updateState.collectAsStateWithLifecycle()
    val s = state
    val update = when (s) {
        is app.channelplayer.data.UpdateState.Available -> s.update
        is app.channelplayer.data.UpdateState.Downloading -> s.update
        else -> return
    }
    val downloading = s is app.channelplayer.data.UpdateState.Downloading
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("New version available (build ${update.build})", style = MaterialTheme.typography.titleSmall)
                if (update.notes.isNotBlank()) Text(update.notes, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (downloading) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp))
            } else {
                androidx.compose.material3.Button(onClick = { vm.installUpdate(update) }) { Text("Update") }
            }
        }
    }
}

/** Restores a list's saved scroll position once its items have loaded, then keeps saving it. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
private fun RememberScroll(
    vm: MainViewModel,
    name: String,
    loaded: Boolean,
    read: () -> Pair<Int, Int>,
    restore: suspend (Int, Int) -> Unit,
) {
    var restored by rememberSaveable(name) { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (loaded && !restored) {
            val (i, o) = vm.prefs.scrollPosition(name)
            if (i > 0 || o > 0) restore(i, o)
            restored = true
        }
    }
    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { read() }
            .debounce(400)
            .collect { (i, o) -> vm.prefs.saveScrollPosition(name, i, o) }
    }
}

/**
 * The small video window inside the app, shown after swiping a video down. Tap it to go back to
 * full screen, or close it with the X.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun MiniVideo(
    vm: MainViewModel,
    onFind: () -> Unit,
    areaWidth: androidx.compose.ui.unit.Dp,
    areaHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val show by vm.player.miniVideo.collectAsStateWithLifecycle()
    val now by vm.player.state.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    if (!show || !now.isVideo) return
    val controller = vm.player.controller ?: return
    LaunchedEffect(Unit) { vm.player.setVideoEnabled(true) }
    val density = LocalDensity.current
    // Position (from the bottom-right corner) and size are kept while the app runs.
    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(0f) }
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    val width = 220.dp * scale
    val height = 124.dp * scale
    val margin = 8.dp
    val maxX = with(density) { (areaWidth - width - margin * 2).toPx().coerceAtLeast(0f) }
    val maxY = with(density) { (areaHeight - height - margin * 2).toPx().coerceAtLeast(0f) }
    val clampedX = offsetX.coerceIn(-maxX, 0f)
    val clampedY = offsetY.coerceIn(-maxY, 0f)
    Box(
        modifier
            .padding(margin)
            .offset { androidx.compose.ui.unit.IntOffset(clampedX.toInt(), clampedY.toInt()) }
            .pointerInput(maxX, maxY) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(0.6f, 2.2f)
                    offsetX = (offsetX.coerceIn(-maxX, 0f) + pan.x).coerceIn(-maxX, 0f)
                    offsetY = (offsetY.coerceIn(-maxY, 0f) + pan.y).coerceIn(-maxY, 0f)
                }
            },
    ) {
        Box(
            Modifier
                .width(width)
                .height(height)
                .clip(RoundedCornerShape(12.dp))
                .background(androidx.compose.ui.graphics.Color.Black),
        ) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx ->
                    androidx.media3.ui.PlayerView(ctx).apply {
                        useController = false
                        player = controller
                    }
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            // A transparent layer on top so taps open the full player instead of reaching the video view.
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            Box(Modifier.fillMaxSize().combinedClickable(
                onClick = { context.startActivity(android.content.Intent(context, VideoActivity::class.java)) },
                onLongClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    onFind()
                },
            ))
            Row(Modifier.align(Alignment.TopEnd)) {
                IconButton(onClick = { vm.player.playPause() }) {
                    Icon(if (now.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = androidx.compose.ui.graphics.Color.White)
                }
                IconButton(onClick = { vm.player.pause(); vm.player.miniVideo.value = false }) {
                    Icon(Icons.Default.Close, "Close", tint = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
    }
}
