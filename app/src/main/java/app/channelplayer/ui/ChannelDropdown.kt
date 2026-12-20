package app.channelplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat

/** "Channel: All ▾" — picks which channel a list shows, with counts. Replaces the sideways-scrolling chips. */
@Composable
fun ChannelDropdown(vm: MainViewModel, counts: Map<Long, Int>, total: Int) {
    val all by vm.channels.collectAsStateWithLifecycle()
    val filter by vm.channelFilter.collectAsStateWithLifecycle()
    // Only channels that have something in this section (plus the one picked, so it can be switched back).
    val channels = all.filter { (counts[it.chatId] ?: 0) > 0 || it.chatId == filter }
    if (channels.size < 2 && filter == 0L) return
    var open by remember { mutableStateOf(false) }
    val fmt = NumberFormat.getInstance()
    val selected = channels.firstOrNull { it.chatId == filter }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Channel: " + (selected?.let { "${it.title} · ${fmt.format(counts[it.chatId] ?: 0)}" } ?: "All · ${fmt.format(total)}"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 480.dp)) {
            DropdownMenuItem(
                text = { Text("All · ${fmt.format(total)}") },
                onClick = { open = false; vm.channelFilter.value = 0 },
                trailingIcon = { if (filter == 0L) Icon(Icons.Default.Check, null) },
            )
            channels.forEach { ch ->
                DropdownMenuItem(
                    text = { Text("${ch.title} · ${fmt.format(counts[ch.chatId] ?: 0)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { open = false; vm.channelFilter.value = ch.chatId },
                    trailingIcon = { if (filter == ch.chatId) Icon(Icons.Default.Check, null) },
                )
            }
        }
    }
}
