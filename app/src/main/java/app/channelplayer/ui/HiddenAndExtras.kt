package app.channelplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** Asks for the hidden-mode PIN; [onOk] runs when it's right. "Forgot PIN" leads to a reset. */
@Composable
fun PinDialog(vm: MainViewModel, title: String, onOk: () -> Unit, onClose: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    if (forgot) { ResetPinDialog(vm, onDone = { forgot = false; if (it) onOk() }); return }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    pin, { pin = it.filter { c -> c.isDigit() }.take(12); wrong = false },
                    label = { Text("PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = wrong,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (wrong) Text("Wrong PIN", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { forgot = true }) { Text("Forgot PIN?") }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (vm.checkHiddenPin(pin)) onOk() else wrong = true }, enabled = pin.length >= 4) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** Sets a new PIN (4 to 12 digits). Shows the recovery code once when there's no Telegram password. */
@Composable
fun NewPinDialog(vm: MainViewModel, onDone: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    code?.let { c ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Your recovery code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your Telegram account has no two-step password, so this code is how you reset a forgotten PIN. It's shown only now. Write it down somewhere safe.")
                    Text(c, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { TextButton(onClick = { onDone(true) }) { Text("I saved it") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Set a hidden-mode PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You'll need it to show hidden channels again. If you forget it, you can reset it with your Telegram two-step password.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(pin, { pin = it.filter { c -> c.isDigit() }.take(12) }, label = { Text("New PIN (4–12 digits)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(again, { again = it.filter { c -> c.isDigit() }.take(12) }, label = { Text("Repeat PIN") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    isError = again.isNotEmpty() && again != pin, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = {
                busy = true
                scope.launch { val c = vm.setHiddenPin(pin); busy = false; if (c != null) code = c else onDone(true) }
            }, enabled = !busy && pin.length >= 4 && pin == again) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } },
    )
}

/** A forgotten PIN: confirm with the Telegram two-step password (or the recovery code), then set a new one. */
@Composable
fun ResetPinDialog(vm: MainViewModel, onDone: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val hasPassword by produceState<Boolean?>(null) { value = vm.hasTelegramPassword() }
    var secret by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var ok by remember { mutableStateOf(false) }
    if (ok) { NewPinDialog(vm) { onDone(it) }; return }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Reset the PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (hasPassword) {
                    null -> CircularProgressIndicator()
                    true -> Text("Enter your Telegram two-step verification password. Telegram checks it; the app doesn't keep it.", style = MaterialTheme.typography.bodySmall)
                    false -> Text("Enter the recovery code you got when you set the PIN.", style = MaterialTheme.typography.bodySmall)
                }
                if (hasPassword != null) OutlinedTextField(
                    secret, { secret = it; wrong = false },
                    label = { Text(if (hasPassword == true) "Telegram password" else "Recovery code") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(), isError = wrong,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (wrong) Text(if (hasPassword == true) "Telegram says that password is wrong." else "That code is wrong.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                busy = true
                scope.launch {
                    val good = if (hasPassword == true) vm.checkTelegramPassword(secret) else vm.checkRecoveryCode(secret)
                    secret = ""
                    busy = false
                    if (good) ok = true else wrong = true
                }
            }, enabled = !busy && secret.isNotBlank() && hasPassword != null) { Text("Check") }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } },
    )
}

/** Settings: hidden mode. The channel list opens only with the PIN. */
@Composable
fun HiddenModeSettings(vm: MainViewModel) {
    val hidden by vm.prefs.hiddenChats.collectAsStateWithLifecycle()
    val hiding by vm.prefs.hiding.collectAsStateWithLifecycle()
    var stage by remember { mutableStateOf("") } // "", "pin", "new", "list", "change"
    SectionTitle(
        "Hidden mode",
        "Hide chosen channels everywhere in the app: songs, videos, photos, search, playlists and the play queue. " +
            "Turn it on from the side menu; showing them again needs the PIN. They're still visible in Telegram itself.",
    )
    Text(
        when {
            !vm.hasHiddenPin -> "Not set up yet."
            hiding -> "On. Hidden channels are hidden."
            else -> "Off. Turn it on from the side menu."
        },
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = { stage = if (vm.hasHiddenPin) "pin" else "new" }, modifier = Modifier.fillMaxWidth()) {
        Text(if (vm.hasHiddenPin) "Choose hidden channels…" else "Set up hidden mode…")
    }
    if (vm.hasHiddenPin) TextButton(onClick = { stage = "changePin" }) { Text("Change PIN") }
    when (stage) {
        "new" -> NewPinDialog(vm) { ok -> stage = if (ok) "list" else "" }
        "pin" -> PinDialog(vm, "Enter PIN", onOk = { stage = "list" }, onClose = { stage = "" })
        "changePin" -> PinDialog(vm, "Enter your current PIN", onOk = { stage = "new2" }, onClose = { stage = "" })
        "new2" -> NewPinDialog(vm) { stage = "" }
        "list" -> HiddenChannelsDialog(vm, hidden) { stage = "" }
    }
}

@Composable
private fun HiddenChannelsDialog(vm: MainViewModel, hidden: Set<Long>, onClose: () -> Unit) {
    val all by vm.allChannels.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf(hidden) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Hidden channels") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                all.forEach { ch ->
                    Row(Modifier.fillMaxWidth().clickable { chosen = if (ch.chatId in chosen) chosen - ch.chatId else chosen + ch.chatId }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(ch.chatId in chosen, { on -> chosen = if (on) chosen + ch.chatId else chosen - ch.chatId })
                        Text(ch.title)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.setHiddenChannels(chosen); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** After adding a channel: "Hide it in hidden mode too?" */
@Composable
fun AskHideDialog(vm: MainViewModel) {
    val ask by vm.askHide.collectAsStateWithLifecycle()
    val (_, title) = ask ?: return
    AlertDialog(
        onDismissRequest = { vm.answerAskHide(false) },
        title = { Text("Add to hidden mode?") },
        text = { Text("Should $title be hidden too when hidden mode is on?") },
        confirmButton = { TextButton(onClick = { vm.answerAskHide(true) }) { Text("Hide it") } },
        dismissButton = { TextButton(onClick = { vm.answerAskHide(false) }) { Text("No") } },
    )
}

/** What changed in each version, from the notes posted with each update. */
@Composable
fun ChangelogDialog(vm: MainViewModel, onClose: () -> Unit) {
    val list by produceState<List<app.channelplayer.data.AvailableUpdate>?>(null) { value = vm.changelog() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("What's new") },
        text = {
            val l = list
            when {
                l == null -> CircularProgressIndicator()
                l.isEmpty() -> Text("Couldn't load the changelog. Join the updates channel and try again.")
                else -> Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    l.forEach { u ->
                        Text("0.1.${u.build}" + if (u.build == vm.currentBuild) "  (this version)" else "", fontWeight = FontWeight.Bold)
                        Text(u.notes.ifBlank { "Improvements and fixes." }, style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** Listening stats (hold the version in the side menu). */
@Composable
fun StatsDialog(vm: MainViewModel, onClose: () -> Unit) {
    val st by produceState<MainViewModel.Stats?>(null) { value = vm.stats() }
    fun hours(ms: Long): String {
        val h = ms / 3_600_000; val m = ms / 60_000 % 60
        return if (h > 0) "$h h $m min" else "$m min"
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Your listening") },
        text = {
            val s = st
            if (s == null) { CircularProgressIndicator(); return@AlertDialog }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s.totalMs == 0L) Text("Nothing counted yet. Play something for a while and come back.")
                else {
                    StatLine("Total played", hours(s.totalMs))
                    StatLine("Music", hours(s.songsMs))
                    StatLine("Videos", hours(s.videosMs))
                    s.topArtist?.let { StatLine("Top artist", "$it · ${hours(s.topArtistMs)}") }
                    s.topSong?.let { StatLine("Most played song", "${it.artist.ifBlank { "?" }} – ${it.title} · ${it.plays}×") }
                    s.topVideo?.let { StatLine("Most played video", "${it.title} · ${it.plays}×") }
                    StatLine("Different songs and videos", "${s.distinct}")
                }
                Text(
                    if (s.since > 0) "Counting since " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(s.since)) + "."
                    else "Counting starts with the next song you play.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun StatLine(label: String, value: String) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(10.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
