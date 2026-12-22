package app.channelplayer.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.AuthState

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The neon themes are all dark, so the status bar icons are always light.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (Build.VERSION.SDK_INT < 29) {
            // Needed on old Android versions to save songs and videos to the phone.
            notificationPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        setContent {
            ChannelPlayerTheme {
                Surface(Modifier.fillMaxSize()) { Root(vm) }
            }
        }
    }
}

@Composable
private fun Root(vm: MainViewModel) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    // A short message near the bottom, above the mini player. It lets taps through, so buttons under it (like Save in the
    // photo viewer) keep working while it shows.
    var shown by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var counter by remember { mutableIntStateOf(0) }
    LaunchedEffect(toast) {
        val t = toast ?: return@LaunchedEffect
        counter++
        shown = counter to t
        vm.toast.value = null
    }
    LaunchedEffect(shown) {
        if (shown != null) { kotlinx.coroutines.delay(2500); shown = null }
    }
    Box(Modifier.fillMaxSize()) {
        when (auth) {
            AuthState.Ready -> MainScreen(vm)
            AuthState.Loading, AuthState.LoggingOut, AuthState.Closed -> LoadingScreen(vm)
            else -> AuthScreen(vm, auth)
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = shown != null,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
        ) {
            var last by remember { mutableStateOf("") }
            shown?.let { last = it.second }
            Box(
                Modifier
                    .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(last, color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
