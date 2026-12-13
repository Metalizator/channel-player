package app.channelplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
        Text("Account", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { confirmLogout = true }) { Text("Sign out of Telegram") }
        TextButton(onClick = { vm.resetApp() }) { Text("Reset app (clears API keys, session and library)") }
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
