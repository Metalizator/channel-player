package app.channelplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.asImageBitmap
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

/** A channel's pinned posts as a menu. Links open the posts they point to right here, with Back. */
@Composable
fun PinnedPostsDialog(vm: MainViewModel) {
    val chatId by vm.pinnedFor.collectAsStateWithLifecycle()
    val stack by vm.postStack.collectAsStateWithLifecycle()
    // Also opens on its own for a post link shared from Telegram.
    val id = chatId ?: stack.lastOrNull()?.chatId ?: return
    val channels by vm.channels.collectAsStateWithLifecycle()
    val posts by vm.pinned.collectAsStateWithLifecycle()
    val error by vm.pinnedError.collectAsStateWithLifecycle()
    val loading by vm.linkLoading.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(chatId) { val c = chatId; if (c != null) { vm.postStack.value = emptyList(); vm.loadPinned(c) } }
    val close = { vm.pinnedFor.value = null; vm.postStack.value = emptyList() }
    val back = { vm.postStack.value = vm.postStack.value.dropLast(1) }
    androidx.activity.compose.BackHandler(stack.isNotEmpty()) { back() }
    val onLink: (app.channelplayer.data.PostLink) -> Unit = { link ->
        if (link.external) vm.openExternal(context, link.url) else vm.openLink(context, link.url)
    }
    AlertDialog(
        onDismissRequest = { if (stack.isNotEmpty()) back() else close() },
        title = { Text(if (stack.isEmpty()) "Pinned posts" else "Post") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                val top = stack.lastOrNull()
                if (top != null) {
                    LazyColumn(Modifier.heightIn(max = 520.dp)) {
                        item { PostCard(top, maxLines = Int.MAX_VALUE, opened = true, onLink = onLink, vm = vm) }
                    }
                    return@Column
                }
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
                            PostCard(post, maxLines = if (post.textLinks.isNotEmpty()) Int.MAX_VALUE else 8, onLink = onLink, vm = vm)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (stack.isNotEmpty()) TextButton(onClick = back) { Text("Back") }
            else TextButton(onClick = close) { Text("Close") }
        },
        dismissButton = { if (stack.isNotEmpty()) TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun PostCard(post: app.channelplayer.data.PinnedPost, maxLines: Int, opened: Boolean = false, onLink: (app.channelplayer.data.PostLink) -> Unit, vm: MainViewModel? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (vm != null && (post.kind == "photo" || post.kind == "video")) PostPreview(vm, post, full = opened)
            if (vm != null && post.songsAfter.isNotEmpty()) PostSongs(vm, post)
            if (opened && vm != null && post.inLibrary.isNotEmpty() && post.inLibrary != "photo") {
                androidx.compose.material3.Button(onClick = { vm.openPostMedia(post) }, modifier = Modifier.fillMaxWidth()) {
                    Text(when (post.inLibrary) { "photo" -> "Show in Photos"; "video" -> "Play video"; else -> "Play song" })
                }
            }
            if (opened && post.kind.isNotEmpty() && post.inLibrary.isEmpty()) Text(
                "This ${post.kind} isn't in your library here, so it opens in Telegram.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The text with its links in place, like in Telegram; only the post's buttons go below it.
            if (post.text.isNotBlank()) {
                val linkColor = MaterialTheme.colorScheme.primary
                val annotated = androidx.compose.runtime.remember(post) {
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(post.text)
                        for ((start, end, link) in post.textLinks) {
                            if (start < 0 || end > post.text.length || start >= end) continue
                            addLink(
                                androidx.compose.ui.text.LinkAnnotation.Clickable(
                                    tag = link.url,
                                    styles = androidx.compose.ui.text.TextLinkStyles(
                                        androidx.compose.ui.text.SpanStyle(color = linkColor, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                                    ),
                                ) { onLink(link) },
                                start, end,
                            )
                        }
                    }
                }
                Text(
                    annotated,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            (if (post.text.isBlank()) post.links else post.buttons).forEach { link ->
                OutlinedButton(onClick = { onLink(link) }, modifier = Modifier.fillMaxWidth()) {
                    Text(link.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The photo (or video thumbnail) of an opened post. */
@Composable
private fun PostPreview(vm: MainViewModel, post: app.channelplayer.data.PinnedPost, full: Boolean = true) {
    val image by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, post.chatId, post.messageId) {
        val path = if (post.kind == "photo") vm.photoPath(post.chatId, post.messageId, full = full)
        else vm.videoThumbPath(post.chatId, post.messageId)
        value = path?.let { p ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(p) }
        }?.asImageBitmap()
    }
    val img = image
    if (img == null) {
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        androidx.compose.foundation.Image(
            img, null,
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().heightIn(max = if (full) 360.dp else 180.dp)
                .clickable { if (post.inLibrary.isNotEmpty()) vm.openPostMedia(post) },
        )
    }
}

/** The songs posted right after a post (an album's tracks after its cover), ready to play. */
@Composable
private fun PostSongs(vm: MainViewModel, post: app.channelplayer.data.PinnedPost) {
    val rows by androidx.compose.runtime.produceState<List<app.channelplayer.data.TrackRow>?>(null, post.chatId, post.messageId) {
        value = vm.tracksFor(post.chatId, post.songsAfter)
    }
    val list = rows ?: return
    val missing = post.songsAfter.size - list.size
    Text("${post.songsAfter.size} songs", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    if (list.isNotEmpty()) {
        androidx.compose.material3.Button(onClick = { vm.playFrom(list, 0) }, modifier = Modifier.fillMaxWidth()) { Text("Play all") }
        list.forEachIndexed { i, t ->
            Text(
                "${i + 1}. " + listOf(t.displayArtist, t.displayTitle).filter { it.isNotBlank() }.joinToString(" \u2013 "),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clickable { vm.playFrom(list, i) }.padding(vertical = 8.dp),
            )
        }
    }
    if (missing > 0) Text(
        "$missing of them aren't in your library yet. Add this channel to play them here.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
