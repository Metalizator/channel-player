package app.channelplayer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val CACHE_STEPS_MB = listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 32768)

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val limit by vm.prefs.cacheLimitMb.collectAsStateWithLifecycle()
    val used by vm.cacheBytes.collectAsStateWithLifecycle()
    var confirmLogout by remember { mutableStateOf(false) }
    val activity = LocalContext.current as? android.app.Activity
    LaunchedEffect(Unit) { vm.refreshCacheSize() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {

        // Quick actions first, so they're always close.
        if (vm.prefs.appLock) {
            OutlinedButton(onClick = { activity?.let { AppLock.lockNow(it) } }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Lock, null); Spacer(Modifier.padding(4.dp)); Text("Lock now")
            }
        }
        OutlinedButton(onClick = { activity?.let { vm.exitApp(it) } }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Filled.ExitToApp, null); Spacer(Modifier.padding(4.dp)); Text("Exit app")
        }

        HorizontalDivider()
        SectionTitle("Look")
        val theme by vm.prefs.theme.collectAsStateWithLifecycle()
        ChoiceRow("Theme", NeonTheme.entries.map { it.label to it.id }, theme) { vm.prefs.setTheme(it) }

        HorizontalDivider()
        SectionTitle(
            "Cache",
            "Songs and videos stream from Telegram. What you've played stays on the phone so it replays without internet. " +
                "When the cache passes the limit, what was played longest ago is removed first. Files used in the last " +
                "few minutes are never removed, so the cache can be a little over the limit for a moment.",
        )
        ChoiceRow(
            "Limit",
            CACHE_STEPS_MB.map { formatMb(it) to it },
            CACHE_STEPS_MB.firstOrNull { it >= limit } ?: limit,
        ) { vm.setCacheLimit(it) }
        Text("In use: ${formatBytes(used)}", style = MaterialTheme.typography.bodySmall)

        HorizontalDivider()
        SectionTitle(
            "Playback",
            "Preload: while a song plays, this many of the next songs download in the background, so skipping is instant " +
                "and they play without signal.\n\nLeaving a video: what happens when you leave the app while a video plays. " +
                "Every video remembers where you stopped.",
        )
        val preload by vm.prefs.preloadCount.collectAsStateWithLifecycle()
        ChoiceRow("Preload next songs", listOf(0, 1, 2, 3, 5, 10).map { (if (it == 0) "Off" else "$it") to it }, preload) {
            vm.setPreloadCount(it)
        }
        var leave by remember { mutableStateOf(vm.videoLeaveMode) }
        ChoiceRow("Leaving a video", listOf("Small window" to "pip", "Sound only" to "audio", "Pause" to "pause"), leave) {
            leave = it; vm.videoLeaveMode = it
        }
        var autoplay by remember { mutableStateOf(vm.prefs.autoplayNextVideo) }
        CheckRow("Play the next video automatically", autoplay) { autoplay = it; vm.prefs.autoplayNextVideo = it }

        HorizontalDivider()
        AppLockSection(vm)

        HorizontalDivider()
        PlaylistsSection(vm)

        HorizontalDivider()
        BackupSection(vm)

        HorizontalDivider()
        UpdatesSection(vm)

        HorizontalDivider()
        SectionTitle("Account", "Sign out ends this phone's Telegram session for the app. Your channels in Telegram aren't touched.")
        OutlinedButton(onClick = { confirmLogout = true }, modifier = Modifier.fillMaxWidth()) { Text("Sign out of Telegram") }
        ApiKeysSection(vm)
        TextButton(onClick = { vm.resetApp() }) { Text("Reset app") }

        HorizontalDivider()
        Text("TG Media Player", style = MaterialTheme.typography.titleMedium)
        Text("by Metalizator", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(24.dp))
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

/** A section title with a small ? that explains the section, so the screen itself stays short. */
@Composable
fun SectionTitle(title: String, help: String? = null) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (help != null) IconButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.HelpOutline, "About $title", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open && help != null) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Text(help) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("OK") } },
        )
    }
}

/** "Label ........ Value ▾" — tap to pick from a dropdown. */
@Composable
fun <T> ChoiceRow(label: String, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, modifier = Modifier.weight(1f))
            Text(options.firstOrNull { it.second == selected }?.first ?: "", color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
            options.forEach { (text, value) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onSelect(value) })
            }
        }
    }
}

@Composable
fun CheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onChange, enabled = enabled)
        Text(label)
    }
}

private fun formatMb(mb: Int): String = if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "${b / 1024} KB"
}

@Composable
private fun AppLockSection(vm: MainViewModel) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(vm.prefs.appLock) }
    var after by remember { mutableStateOf(vm.prefs.appLockAfterSec) }
    SectionTitle(
        "App lock",
        "The app asks for your fingerprint, face, or the phone's PIN, pattern or password when it opens. " +
            "Music keeps playing while it's locked.",
    )
    CheckRow("Lock the app", on) { want ->
        if (want && !AppLock.available(context)) {
            vm.toast.value = "Set up a fingerprint, face or screen lock in Android settings first"
        } else {
            vm.prefs.appLock = want
            AppLock.unlocked = true
            on = want
        }
    }
    if (on) {
        ChoiceRow(
            "Lock again after",
            listOf("Right away" to 0, "1 minute" to 60, "5 minutes" to 300, "30 minutes" to 1800),
            after,
        ) { vm.prefs.appLockAfterSec = it; after = it }
    }
}

/** The two opt-in deletion directions, and the confirm card when a lot would be deleted at once. */
@Composable
fun DeletionSyncOptions(vm: MainViewModel) {
    val prefs = vm.prefs
    var confirm by remember { mutableStateOf<String?>(null) }
    SectionTitle(
        "Deleting songs",
        "Both are off unless you turn them on. Only songs that sync has paired are deleted, and songs deleted before you " +
            "turn an option on are left alone. Telegram doesn't report posts deleted while the app is closed, so the whole " +
            "channel is re-checked about twice a day and when you tap Sync now. If a lot disappears at once, sync asks first.",
    )
    CheckRow("Deleted from folder → delete post", prefs.syncDeletePosts) { on -> if (on) confirm = "posts" else vm.setSyncDeletePosts(false) }
    CheckRow("Post deleted → delete from folder", prefs.syncDeleteFiles) { on -> if (on) confirm = "files" else vm.setSyncDeleteFiles(false) }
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
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onYes, modifier = Modifier.fillMaxWidth()) { Text(yes) }
            OutlinedButton(onClick = onNo, modifier = Modifier.fillMaxWidth()) { Text("Keep, turn off") }
        }
    }
}

@Composable
private fun PlaylistsSection(vm: MainViewModel) {
    val context = LocalContext.current
    val message by vm.playlistMessage.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var showMissing by remember { mutableStateOf<app.channelplayer.data.PlaylistEntity?>(null) }
    SectionTitle(
        "Playlists",
        "Poweramp playlists show up in Music, matched to the songs in your channels.\n\n" +
            "Connect Poweramp: Poweramp asks once whether to allow access.\n\n" +
            "Or export them in Poweramp (Library → Playlists → ⋮ → Export) into the synced folder; " +
            "M3U files there are read every time the app opens.\n\n" +
            "Missing shows songs from a playlist that aren't in your channels yet.",
    )
    OutlinedButton(onClick = { vm.connectPoweramp(context) }, modifier = Modifier.fillMaxWidth()) { Text("Connect Poweramp") }
    Button(onClick = { vm.refreshPlaylists() }, modifier = Modifier.fillMaxWidth()) { Text("Refresh playlists") }
    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    playlists.filter { it.matched < it.total }.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${p.name}: ${p.matched} of ${p.total} found", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { showMissing = p }) { Text("Missing") }
        }
    }
    showMissing?.let { p ->
        AlertDialog(
            onDismissRequest = { showMissing = null },
            title = { Text("Not in your channels") },
            text = {
                Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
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
    SectionTitle(
        "Backup",
        "Saves your channels, the scanned library and your settings to one file. In the file picker you can choose " +
            "Google Drive. After a reinstall, restore the file and sign in, with no rescan needed.",
    )
    CheckRow("Keep the backup file updated", keepUpdated) { keepUpdated = it }
    Button(onClick = { create.launch("tg-media-player-backup.json.gz") }, modifier = Modifier.fillMaxWidth()) { Text("Back up…") }
    OutlinedButton(onClick = { open.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Restore…") }
    if (autoUri != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Automatic backup is on.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.stopAutoBackup(); autoUri = null }) { Text("Turn off") }
        }
    }
}

@Composable
private fun ApiKeysSection(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Use different API keys…") }
    if (open) {
        var id by remember { mutableStateOf("") }
        var hash by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Use different API keys") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        (if (vm.prefs.hasCustomKeys) "Using your own API keys now. " else "Using the keys built into the app now. ") +
                            "Get keys at my.telegram.org → API development tools. You'll sign in again; your library is kept.",
                    )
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
    SectionTitle("Updates")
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
            else -> ""
        },
        style = MaterialTheme.typography.bodySmall,
    )
    (state as? app.channelplayer.data.UpdateState.Available)?.let { a ->
        Button(onClick = { vm.installUpdate(a.update) }, modifier = Modifier.fillMaxWidth()) { Text("Update") }
    }
    OutlinedButton(onClick = { vm.checkForUpdates() }, modifier = Modifier.fillMaxWidth()) { Text("Check for updates") }
    if (devMode) {
        TextButton(onClick = { showIds = true; vm.loadChats() }) { Text("Show chat IDs") }
        TextButton(onClick = { devMode = false; vm.prefs.developerMode = false }) { Text("Hide developer tools") }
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
