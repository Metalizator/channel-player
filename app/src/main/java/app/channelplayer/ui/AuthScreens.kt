package app.channelplayer.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.data.AuthState

@Composable
fun LoadingScreen(vm: MainViewModel) {
    val error by vm.authError.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
        if (error == null) {
            CircularProgressIndicator()
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(error!!, color = MaterialTheme.colorScheme.error)
                Button(onClick = { vm.resetApp() }) { Text("Reset app") }
            }
        }
    }
}

@Composable
fun AuthScreen(vm: MainViewModel, state: AuthState) {
    val error by vm.authError.collectAsStateWithLifecycle()
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(32.dp))
        Text("TG Music Player", style = MaterialTheme.typography.headlineMedium)
        when (state) {
            AuthState.NeedApiCredentials -> ApiCredentialsStep(vm)
            AuthState.WaitPhone -> SingleFieldStep(
                title = "Sign in to Telegram",
                body = "Enter your phone number with the country code. Telegram will send you a code.",
                label = "Phone number",
                keyboardType = KeyboardType.Phone,
                button = "Send code",
                onSubmit = vm.telegram::submitPhone,
            )
            is AuthState.WaitCode -> SingleFieldStep(
                title = "Enter the code",
                body = "Telegram sent a code to ${state.phone}, usually as a message in the Telegram app.",
                label = "Code",
                keyboardType = KeyboardType.NumberPassword,
                button = "Continue",
                onSubmit = vm.telegram::submitCode,
            )
            is AuthState.WaitPassword -> SingleFieldStep(
                title = "Two-step verification",
                body = if (state.hint.isBlank()) "Enter your Telegram cloud password." else "Enter your cloud password. Hint: ${state.hint}",
                label = "Password",
                keyboardType = KeyboardType.Password,
                password = true,
                button = "Sign in",
                onSubmit = vm.telegram::submitPassword,
            )
            else -> Unit
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) vm.importBackup(uri)
        }
        TextButton(onClick = { restore.launch(arrayOf("*/*")) }) { Text("Restore library from a backup file") }
        if (state != AuthState.NeedApiCredentials) {
            TextButton(onClick = { vm.resetApp() }) { Text("Start over") }
        }
    }
}

@Composable
private fun ApiCredentialsStep(vm: MainViewModel) {
    val context = LocalContext.current
    var apiId by rememberSaveable { mutableStateOf("") }
    var apiHash by rememberSaveable { mutableStateOf("") }
    Text("Connect your Telegram account", style = MaterialTheme.typography.titleLarge)
    Text(
        "This app signs in as you, so it can read your channels. Telegram requires every app like this to have " +
            "its own API keys. Get yours at my.telegram.org → API development tools (any app name works), " +
            "then paste them here. They stay on this phone."
    )
    TextButton(onClick = {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps")))
    }) { Text("Open my.telegram.org") }
    OutlinedTextField(
        value = apiId,
        onValueChange = { apiId = it.filter(Char::isDigit) },
        label = { Text("api_id") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = apiHash,
        onValueChange = { apiHash = it.trim() },
        label = { Text("api_hash") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        enabled = apiId.isNotEmpty() && apiHash.length >= 16,
        onClick = { apiId.toIntOrNull()?.let { vm.telegram.submitApiCredentials(it, apiHash) } },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Continue") }
}

@Composable
private fun SingleFieldStep(
    title: String,
    body: String,
    label: String,
    keyboardType: KeyboardType,
    button: String,
    password: Boolean = false,
    onSubmit: (String) -> Unit,
) {
    var value by rememberSaveable(title) { mutableStateOf("") }
    Text(title, style = MaterialTheme.typography.titleLarge)
    Text(body)
    OutlinedTextField(
        value = value,
        onValueChange = { value = it },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(enabled = value.isNotBlank(), onClick = { onSubmit(value) }, modifier = Modifier.fillMaxWidth()) { Text(button) }
}
