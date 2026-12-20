package app.channelplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val CACHE_STEPS_MB = listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 32768)

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val limit by vm.prefs.cacheLimitMb.collectAsStateWithLifecycle()
    val used by vm.cacheBytes.collectAsStateWithLifecycle()
    var slider by remember(limit) { mutableFloatStateOf(CACHE_STEPS_MB.indexOfFirst { it >= limit }.coerceAtLeast(0).toFloat()) }
    var confirmLogout by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshCacheSize() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)

        Text("Streaming cache", style = MaterialTheme.typography.titleMedium)
        Text(
            "Songs stream from Telegram. Songs you've played are kept on the phone so they replay without internet. " +
                "When the cache is full, the songs played longest ago are removed first.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Limit: ${formatMb(CACHE_STEPS_MB[slider.toInt()])} · in use: ${formatBytes(used)}")
        Slider(
            value = slider,
            onValueChange = { slider = it },
            onValueChangeFinished = { vm.setCacheLimit(CACHE_STEPS_MB[slider.toInt()]) },
            valueRange = 0f..(CACHE_STEPS_MB.size - 1).toFloat(),
            steps = CACHE_STEPS_MB.size - 2,
        )

        HorizontalDivider()
        Text("Preload", style = MaterialTheme.typography.titleMedium)
        Text(
            "While a song plays, download this many of the next songs in the background, so skipping is instant " +
                "and they play without signal.",
            style = MaterialTheme.typography.bodyMedium,
        )
        val preload by vm.prefs.preloadCount.collectAsStateWithLifecycle()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in listOf(0, 1, 2, 3, 5, 10)) {
                FilterChip(preload == n, { vm.setPreloadCount(n) }, { Text(if (n == 0) "Off" else "$n") })
            }
        }

        HorizontalDivider()
        Text("Videos", style = MaterialTheme.typography.titleMedium)
        Text("When you leave the app while a video plays:", style = MaterialTheme.typography.bodyMedium)
        var leave by remember { mutableStateOf(vm.videoLeaveMode) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(leave == "pip", { leave = "pip"; vm.videoLeaveMode = "pip" }, { Text("Small window") })
            FilterChip(leave == "audio", { leave = "audio"; vm.videoLeaveMode = "audio" }, { Text("Sound only") })
            FilterChip(leave == "pause", { leave = "pause"; vm.videoLeaveMode = "pause" }, { Text("Pause") })
        }
        var autoplay by remember { mutableStateOf(vm.prefs.autoplayNextVideo) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(autoplay, { autoplay = it; vm.prefs.autoplayNextVideo = it })
            Text("Play the next video automatically (5-second countdown you can cancel)")
        }
        Text(
            "Either way, every video remembers where you stopped and continues from there.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        AppLockSection(vm)

        HorizontalDivider()
        FolderSyncSection(vm)

        HorizontalDivider()
        PlaylistsSection(vm)

        HorizontalDivider()
        BackupSection(vm)

        HorizontalDivider()
        UpdatesSection(vm)

        HorizontalDivider()
        val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
        OutlinedButton(onClick = { activity?.let { vm.exitApp(it) } }) { Text("Exit app (stops playback)") }

        HorizontalDivider()
        Text("Account", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { confirmLogout = true }) { Text("Sign out of Telegram") }
        ApiKeysSection(vm)
        TextButton(onClick = { vm.resetApp() }) { Text("Reset app (clears session, settings and library)") }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Sign out?") },
            text = { Text("Your library list in this app is cleared. Your channels in Telegram aren't touched.") },
            confirmButton = { TextButton(onClick = { confirmLogout = false; vm.logOut() }) { Text("Sign out") } },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } },
        )
    }
}

private fun formatMb(mb: Int): String = if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"

private fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

@Composable
private fun AppLockSection(vm: MainViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var on by remember { mutableStateOf(vm.prefs.appLock) }
    var after by remember { mutableStateOf(vm.prefs.appLockAfterSec) }
    Text("App lock", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, { want ->
            if (want && !AppLock.available(context)) {
                vm.toast.value = "Set up a fingerprint, face or screen lock in Android settings first"
            } else {
                vm.prefs.appLock = want
                AppLock.unlocked = true
                on = want
            }
        })
        Text("Ask for fingerprint, face or the phone's PIN to open the app")
    }
    if (on) {
        Text("Lock again after leaving the app:", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Right away" to 0, "1 minute" to 60, "5 minutes" to 300, "30 minutes" to 1800).forEach { (label, sec) ->
                FilterChip(after == sec, { vm.prefs.appLockAfterSec = sec; after = sec }, { Text(label) })
            }
        }
        Text(
            "Music keeps playing while the app is locked, and the player controls in notifications still work.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FolderSyncSection(vm: MainViewModel) {
    // Read so the section redraws when a sync setting changes.
    vm.syncSettingsChanged.collectAsStateWithLifecycle().value
    val status by vm.syncStatus.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setSyncFolder(uri)
    }
    var channelMenu by remember { mutableStateOf(false) }
    val prefs = vm.prefs
    val chosen = channels.firstOrNull { it.chatId == prefs.syncChat }

    Text("Folder sync", style = MaterialTheme.typography.titleMedium)
    Text(
        "Keeps a music folder on this phone and one channel in step. New songs in the folder are posted to the channel, " +
            "and new songs in the channel are downloaded into the folder. Nothing is deleted on either side unless you turn it on below. " +
            "If a file with the same name is on both sides, the phone's file is kept.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Folder: " + (vm.syncFolderName() ?: "not chosen"), modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Choose…") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Channel: " + (chosen?.title ?: "not chosen"), modifier = Modifier.weight(1f))
        androidx.compose.foundation.layout.Box {
            OutlinedButton(onClick = { channelMenu = true }, enabled = channels.isNotEmpty()) { Text("Choose…") }
            androidx.compose.material3.DropdownMenu(channelMenu, { channelMenu = false }) {
                channels.forEach { ch ->
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(ch.title) },
                        onClick = { channelMenu = false; vm.setSyncChat(ch.chatId) },
                    )
                }
            }
        }
    }
    Text("Copy from the channel to the phone:", style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(prefs.syncDownloadMode == 1, { vm.setSyncDownloadMode(1) }, { Text("New posts") })
        FilterChip(prefs.syncDownloadMode == 2, { vm.setSyncDownloadMode(2) }, { Text("Everything") })
        FilterChip(prefs.syncDownloadMode == 0, { vm.setSyncDownloadMode(0) }, { Text("Nothing") })
    }
    Text(
        "\"New posts\" means songs posted after you turned sync on. \"Everything\" downloads the whole channel, which can be many gigabytes.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(prefs.syncWifiOnly, { vm.setSyncWifiOnly(it) })
        Text("Only on Wi-Fi")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(prefs.syncEnabled, { vm.setSyncEnabled(it) }, enabled = prefs.syncFolder != null && chosen != null)
        Text("Sync automatically in the background (about every hour)")
    }
    DeletionSyncOptions(vm)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            status.running -> OutlinedButton(onClick = { vm.pauseSync() }, enabled = !status.stopping) {
                Text(if (status.stopping) "Pausing…" else "Pause")
            }
            prefs.syncPaused -> Button(onClick = { vm.resumeSync() }, enabled = prefs.syncFolder != null && chosen != null) { Text("Resume") }
            else -> Button(onClick = { vm.syncNow() }, enabled = prefs.syncFolder != null && chosen != null) { Text("Sync now") }
        }
        if (status.running) androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp))
        TextButton(onClick = { vm.findDuplicates() }, enabled = chosen != null) { Text("Find duplicates") }
    }
    Text(
        "Pause lets the files being copied right now finish, then stops until you tap Resume. " +
            "Progress is saved after every file, so nothing starts over.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val dups by vm.duplicates.collectAsStateWithLifecycle()
    dups?.let { list ->
        val extra = list.sumOf { it.extra.size }
        AlertDialog(
            onDismissRequest = { vm.duplicates.value = null },
            title = { Text(if (list.isEmpty()) "No duplicates" else "$extra duplicate posts") },
            text = {
                if (list.isEmpty()) Text("Every song in ${chosen?.title ?: "the channel"} is there only once.")
                else Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "Posts with the same file name and size. Deleting keeps the oldest post of each and removes the rest " +
                            "from the channel for everyone. This can't be undone.",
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
    if (status.message.isNotBlank()) {
        Text(status.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The two opt-in deletion directions, and the confirm card when a lot would be deleted at once. */
@Composable
private fun DeletionSyncOptions(vm: MainViewModel) {
    val prefs = vm.prefs
    var confirm by remember { mutableStateOf<String?>(null) }
    Text("Deleting songs", style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(prefs.syncDeletePosts, { on -> if (on) confirm = "posts" else vm.setSyncDeletePosts(false) })
        Text("When I delete a song from the folder, delete its post in the channel")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(prefs.syncDeleteFiles, { on -> if (on) confirm = "files" else vm.setSyncDeleteFiles(false) })
        Text("When a post is deleted in the channel, delete the song from the folder")
    }
    Text(
        "Both are off unless you turn them on. Only songs that sync has paired are deleted, and songs deleted before you " +
            "turn an option on are left alone. Telegram doesn't report posts deleted while the app is closed, so the whole " +
            "channel is re-checked about twice a day and when you tap Sync now. If a lot disappears at once, sync asks first.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (prefs.syncHeldPosts > 0) HeldDeletion(
        "${prefs.syncHeldPosts} songs are gone from the folder. Delete their posts from the channel too? This can't be undone.",
        yes = "Delete posts", onYes = { vm.approveHeldPosts() }, onNo = { vm.setSyncDeletePosts(false) },
    )
    if (prefs.syncHeldFiles > 0) HeldDeletion(
        "${prefs.syncHeldFiles} posts are gone from the channel. Delete their songs from the phone too? This can't be undone.",
        yes = "Delete songs", onYes = { vm.approveHeldFiles() }, onNo = { vm.setSyncDeleteFiles(false) },
    )
    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (which == "posts") "Delete posts too?" else "Delete phone songs too?") },
            text = {
                Text(
                    if (which == "posts") "From now on, deleting a song from the folder deletes its post in the channel for everyone. " +
                        "Songs you already deleted stay in the channel."
                    else "From now on, deleting a post in the channel deletes the song from the folder on this phone. " +
                        "Posts already deleted are left alone. If you changed the file on the phone, the phone's copy is kept."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (which == "posts") vm.setSyncDeletePosts(true) else vm.setSyncDeleteFiles(true)
                    confirm = null
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HeldDeletion(text: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    androidx.compose.material3.Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onYes) { Text(yes) }
                OutlinedButton(onClick = onNo) { Text("Keep, turn off") }
            }
        }
    }
}

@Composable
private fun PlaylistsSection(vm: MainViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val message by vm.playlistMessage.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var showMissing by remember { mutableStateOf<app.channelplayer.data.PlaylistEntity?>(null) }
    Text("Playlists", style = MaterialTheme.typography.titleMedium)
    Text(
        "Your Poweramp playlists can show up in Music, matched to the songs in your channels. Two ways:\n" +
            "• Connect Poweramp: Poweramp asks once whether to allow access, then they're read straight from Poweramp.\n" +
            "• Or export them in Poweramp (Library → Playlists → ⋮ → Export) into the synced folder. " +
            "M3U files there are read every time the app opens.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { vm.connectPoweramp(context) }) { Text("Connect Poweramp") }
        Button(onClick = { vm.refreshPlaylists() }) { Text("Refresh playlists") }
    }
    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    playlists.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${p.name}: ${p.matched} of ${p.total} found" + if (p.source == "m3u") " (file)" else " (Poweramp)",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (p.matched < p.total) TextButton(onClick = { showMissing = p }) { Text("Missing") }
        }
    }
    showMissing?.let { p ->
        AlertDialog(
            onDismissRequest = { showMissing = null },
            title = { Text("Not found in your channels") },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "These songs from \"${p.name}\" aren't in any of your channels yet. Songs are matched by file name, " +
                            "or by artist and title. Folder sync can upload them.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    p.missing.split('\n').filter { it.isNotBlank() }.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = { TextButton(onClick = { showMissing = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun BackupSection(vm: MainViewModel) {
    var keepUpdated by remember { mutableStateOf(true) }
    var autoUri by remember { mutableStateOf(vm.prefs.autoBackupUri) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if (uri != null) {
            vm.exportBackup(uri, keepUpdated)
            if (keepUpdated) autoUri = uri.toString()
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importBackup(uri)
    }
    Text("Backup", style = MaterialTheme.typography.titleMedium)
    Text(
        "Saves your channels, the scanned library and your settings to one file. In the file picker you can choose " +
            "Google Drive. After a reinstall, restore the file and sign in, with no rescan needed. " +
            "Your basic settings are also saved by Android's own Google backup.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(keepUpdated, { keepUpdated = it })
        Text("Keep this backup file updated automatically")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { create.launch("tg-media-player-backup.json.gz") }) { Text("Back up…") }
        OutlinedButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Restore…") }
    }
    if (autoUri != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Automatic backup is on.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.stopAutoBackup(); autoUri = null }) { Text("Turn off") }
        }
    }
}

@Composable
private fun ApiKeysSection(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    val p = vm.prefs
    Text(
        when {
            p.hasCustomKeys -> "Using your own API keys."
            p.hasBuiltInKeys -> "Using the API keys built into this app."
            else -> "Using your own API keys."
        },
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = { open = true }) { Text("Use different API keys…") }
    if (open) {
        var id by remember { mutableStateOf("") }
        var hash by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Use different API keys") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("From my.telegram.org → API development tools. You'll need to sign in again. Your library is kept.")
                    OutlinedTextField(id, { v -> id = v.filter(Char::isDigit).take(10) }, label = { Text("api_id") }, singleLine = true)
                    OutlinedTextField(hash, { v -> hash = v.trim() }, label = { Text("api_hash") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = id.toIntOrNull() != null && hash.length >= 16,
                    onClick = { open = false; vm.useCustomKeys(id.toInt(), hash) },
                ) { Text("Save and restart") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun UpdatesSection(vm: MainViewModel) {
    val state by vm.updateState.collectAsStateWithLifecycle()
    var showIds by remember { mutableStateOf(false) }
    // Developer tools stay hidden until the version line is tapped 7 times.
    var devTaps by remember { mutableStateOf(0) }
    var devMode by remember { mutableStateOf(vm.prefs.developerMode) }
    Text("Updates", style = MaterialTheme.typography.titleMedium)
    Text(
        "Version 0.1.${vm.currentBuild} (build ${vm.currentBuild})",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null,
        ) {
            if (!devMode && ++devTaps >= 7) {
                devMode = true
                vm.prefs.developerMode = true
                vm.toast.value = "Developer tools turned on"
            }
        },
    )
    Text(
        when (val s = state) {
            is app.channelplayer.data.UpdateState.Checking -> "Checking…"
            is app.channelplayer.data.UpdateState.UpToDate -> "You have the latest version."
            is app.channelplayer.data.UpdateState.Available -> "Build ${s.update.build} is available."
            is app.channelplayer.data.UpdateState.Downloading -> "Downloading build ${s.update.build}…"
            is app.channelplayer.data.UpdateState.Failed -> s.message
            is app.channelplayer.data.UpdateState.NotConfigured -> "This build has no updates channel set."
            else -> if (vm.updateChannelId != 0L) "New versions come from your updates channel." else "This build has no updates channel set."
        },
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { vm.checkForUpdates() }) { Text("Check now") }
        (state as? app.channelplayer.data.UpdateState.Available)?.let { a ->
            Button(onClick = { vm.installUpdate(a.update) }) { Text("Update") }
        }
    }
    if (devMode) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showIds = true; vm.loadChats() }) { Text("Show chat IDs") }
            TextButton(onClick = { devMode = false; vm.prefs.developerMode = false }) { Text("Hide developer tools") }
        }
    }
    if (showIds) {
        val chats by vm.chats.collectAsStateWithLifecycle()
        AlertDialog(
            onDismissRequest = { showIds = false },
            title = { Text("Chat IDs") },
            text = {
                val list = chats
                if (list == null) {
                    Text("Loading…")
                } else {
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.height(400.dp)) {
                        items(list.size) { i ->
                            val c = list[i]
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { vm.copyToClipboard("Chat ID", c.id.toString()) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(c.title, maxLines = 1)
                                Text(c.id.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showIds = false }) { Text("Close") } },
        )
    }
}
