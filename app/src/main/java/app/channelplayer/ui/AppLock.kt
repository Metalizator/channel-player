package app.channelplayer.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.channelplayer.container
import app.channelplayer.data.Prefs

/**
 * App lock. When it's on, the app asks for your fingerprint, face, or the phone's PIN, pattern or password
 * when it opens, and again when you come back after being away longer than the chosen time.
 */
object AppLock {
    const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    @Volatile var unlocked = false
    /** True while the unlock prompt (or the phone's PIN screen) is showing, so it doesn't lock again. */
    @Volatile var authenticating = false
    private var leftAt = 0L

    /** Locks right away and shows the lock screen. */
    fun lockNow(activity: android.app.Activity) {
        unlocked = false
        activity.startActivity(Intent(activity, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Whether this phone has a fingerprint, face or screen lock that can be used. */
    fun available(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    fun install(app: Application, prefs: Prefs) {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                if (!authenticating) leftAt = SystemClock.elapsedRealtime()
            }

            override fun onStart(owner: LifecycleOwner) {
                if (!prefs.appLock || authenticating) return
                val away = SystemClock.elapsedRealtime() - leftAt
                // "Right away" still allows a few seconds, so picking a file or answering a prompt doesn't lock you out.
                val limit = maxOf(prefs.appLockAfterSec, 5) * 1000L
                if (leftAt != 0L && away > limit) unlocked = false
                if (!unlocked) {
                    app.startActivity(
                        Intent(app, LockActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
            }
        })
    }
}

class LockActivity : FragmentActivity() {
    private var message by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChannelPlayerTheme {
                // Back leaves the app instead of getting past the lock.
                BackHandler { moveTaskToBack(true) }
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Default.Lock, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("TG Media Player is locked", style = MaterialTheme.typography.titleLarge)
                        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { prompt() }) { Text("Unlock") }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (AppLock.unlocked || !application.container.prefs.appLock) finish()
        else if (!AppLock.authenticating) prompt()
    }

    private fun prompt() {
        if (!AppLock.available(this)) {
            // The phone's screen lock was removed; there is nothing to check against, so let the user in.
            AppLock.unlocked = true
            finish()
            return
        }
        AppLock.authenticating = true
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                AppLock.authenticating = false
                AppLock.unlocked = true
                finish()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                AppLock.authenticating = false
                message = errString.toString()
            }
        }
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock TG Media Player")
                .setSubtitle("Use your fingerprint, face, or the phone's PIN or password")
                .setAllowedAuthenticators(AppLock.AUTHENTICATORS)
                .build(),
        )
    }
}
