package app.channelplayer.ui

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.ChannelEntity
import java.text.NumberFormat

@Composable
fun ChannelsScreen(vm: MainViewModel) {
    val channels by vm.channels.collectAsStateWithLifecycle()
    val scanError by vm.scanError.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    var byLink by rememberSaveable { mutableStateOf(false) }
    if (byLink) AddByLinkDialog(vm) { byLink = false }

    if (picking) {
        ChatPicker(vm, selected = vm.allChannels.collectAsStateWithLifecycle().value.map { it.chatId }.toSet(), onDone = { picking = false })
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Button(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                Icon(Icons.Default.Add, null)
                Text("Add from my chats")
            }
            androidx.compose.material3.OutlinedButton(onClick = { byLink = true }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Icon(Icons.Default.Link, null)
                Text("Add by link or @name")
            }
            scanError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
        if (channels.isEmpty()) {
            item {
                Text(
                    "Add the channels or groups whose songs, videos and photos you want here. The app reads each one's full history once, " +
                        "from the first post to the newest, and keeps it up to date after that.",
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(channels, key = { it.chatId }) { ch -> ChannelRow(vm, ch) }
    }
}

@Composable
private fun ChannelRow(vm: MainViewModel, ch: ChannelEntity) {
    var menu by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var savePhone by remember { mutableStateOf(false) }
    val copies by vm.phoneCopies.collectAsStateWithLifecycle()
    if (savePhone) SaveToPhoneDialog(vm, ch.chatId) { savePhone = false }
    if (renaming) PlaylistNameDialog("Show name as", vm.channelName(ch), "Save", allowEmpty = true) { n ->
        renaming = false
        // An empty name goes back to the channel's own name.
        if (n != null) vm.prefs.setAlias(ch.chatId, n)
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(vm.channelName(ch), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val fmt = NumberFormat.getInstance()
                val videos = vm.videoCounts.collectAsStateWithLifecycle().value[ch.chatId] ?: 0
                val photos = vm.photoCounts.collectAsStateWithLifecycle().value[ch.chatId] ?: 0
                Text(
                    listOfNotNull(
                        if (ch.trackCount > 0) "${fmt.format(ch.trackCount)} songs" else null,
                        if (videos > 0) "${fmt.format(videos)} videos" else null,
                        if (photos > 0) "${fmt.format(photos)} photos" else null,
                    ).ifEmpty { listOf("Nothing yet") }.joinToString(" · ") + if (ch.scanComplete) "" else " · scanning…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Pinned posts") }, onClick = { menu = false; vm.pinnedFor.value = ch.chatId })
                    if (ch.chatId != vm.prefs.syncChat) {
                        if (ch.chatId in copies) DropdownMenuItem(text = { Text("Stop saving to phone") }, onClick = { menu = false; vm.stopPhoneCopy(ch.chatId) })
                        else DropdownMenuItem(text = { Text("Save to phone…") }, onClick = { menu = false; savePhone = true })
                    }
                    DropdownMenuItem(text = { Text("Show name as…") }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("Scan again from the start") }, onClick = { menu = false; vm.rescan(ch.chatId) })
                    DropdownMenuItem(text = { Text("Remove from library") }, onClick = { menu = false; confirmRemove = true })
                }
            }
        }
        if (!ch.scanComplete) ScanProgress(ch)
        HorizontalDivider()
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${ch.title}?") },
            text = { Text("Its tracks leave your library in this app. Nothing changes in Telegram.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; vm.removeChannel(ch.chatId) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ChatPicker(vm: MainViewModel, selected: Set<Long>, onDone: () -> Unit) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var channelsOnly by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) { vm.loadChats() }
    androidx.activity.compose.BackHandler(onBack = onDone)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Add channels", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("Done") }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search your chats") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(channelsOnly, { channelsOnly = true }, { Text("Channels") })
            FilterChip(!channelsOnly, { channelsOnly = false }, { Text("Channels and groups") })
        }
        val list = chats
        if (list == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            val hidden = vm.hiddenNow.collectAsStateWithLifecycle().value
            val shown = list.filter { it.id !in hidden && (!channelsOnly || it.isChannel) && it.title.contains(query.trim(), ignoreCase = true) }
            val pickerState = androidx.compose.foundation.lazy.rememberLazyListState()
            Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = pickerState) {
                items(shown, key = { it.id }) { chat ->
                    val added = chat.id in selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !added) { vm.addChannel(chat) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(chat.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (added) Icon(Icons.Default.Check, "Added", tint = MaterialTheme.colorScheme.primary)
                        else Icon(Icons.Default.Add, "Add")
                    }
                }
                if (shown.isEmpty()) item { Text("No matching chats.", Modifier.padding(16.dp)) }
                item { Spacer(Modifier.height(24.dp)) }
            }
            ScrollJumpButtons(pickerState, Modifier.align(Alignment.CenterEnd))
            }
        }
    }
}
