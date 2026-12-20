package app.channelplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat

/** Add a channel by its link or @username, including private invite links. */
@Composable
fun AddByLinkDialog(vm: MainViewModel, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val found by vm.linkedChat.collectAsStateWithLifecycle()
    val error by vm.linkError.collectAsStateWithLifecycle()
    val busy by vm.linkBusy.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.linkedChat.value = null; vm.linkError.value = null }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Add by link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; vm.linkedChat.value = null; vm.linkError.value = null },
                    placeholder = { Text("t.me/name, @name or invite link") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                found?.let { f ->
                    val added = channels.any { it.chatId == f.chat.id }
                    Text(f.chat.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            added -> "Already in your channels."
                            f.needsJoin -> "Private. Adding it joins it with your account" +
                                (if (f.memberCount > 0) " (${NumberFormat.getInstance().format(f.memberCount)} members)." else ".")
                            else -> if (f.chat.isChannel) "Public channel. You don't need to join it." else "Group."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            val f = found
            when {
                f == null -> TextButton(onClick = { vm.findByLink(text) }, enabled = text.isNotBlank() && !busy) { Text("Find") }
                channels.any { it.chatId == f.chat.id } -> TextButton(onClick = onClose) { Text("Close") }
                f.needsJoin -> TextButton(onClick = { vm.findByLink(text, join = true) }, enabled = !busy) { Text("Join and add") }
                else -> TextButton(onClick = { vm.addChannel(f.chat); onClose() }) { Text("Add") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** A channel's pinned posts as a menu. Tapping a link opens the post in its section, or in Telegram. */
@Composable
fun PinnedPostsDialog(vm: MainViewModel) {
    val chatId by vm.pinnedFor.collectAsStateWithLifecycle()
    val id = chatId ?: return
    val channels by vm.channels.collectAsStateWithLifecycle()
    val posts by vm.pinned.collectAsStateWithLifecycle()
    val error by vm.pinnedError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(id) { vm.loadPinned(id) }
    val close = { vm.pinnedFor.value = null }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Pinned posts") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (channels.size > 1) ChoiceRow(
                    "Channel",
                    channels.map { vm.channelName(it) to it.chatId },
                    id,
                ) { vm.pinnedFor.value = it }
                val list = posts
                when {
                    list == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Text(error ?: "This channel has no pinned posts.")
                    else -> LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list, key = { it.messageId }) { post ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (post.text.isNotBlank()) Text(
                                        post.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = if (post.links.isEmpty()) 8 else 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    post.links.forEach { link ->
                                        OutlinedButton(onClick = { vm.openLink(context, link.url) }, modifier = Modifier.fillMaxWidth()) {
                                            Text(link.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}
