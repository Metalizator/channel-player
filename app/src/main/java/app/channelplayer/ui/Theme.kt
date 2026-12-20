package app.channelplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.channelplayer.container

/** The neon color themes. The id is what's saved in settings. */
enum class NeonTheme(val id: Int, val label: String, val accent: Color, val accent2: Color, val background: Color, val surface: Color, val text: Color) {
    Violet(0, "Violet Night", Color(0xFFC04BFF), Color(0xFFFF4FA3), Color(0xFF0B0714), Color(0xFF1A1030), Color(0xFFF2E9FF)),
    Synthwave(1, "Synthwave", Color(0xFFFF2BD6), Color(0xFF21E6FF), Color(0xFF140A2C), Color(0xFF24123F), Color(0xFFFDF0FF)),
    Green(2, "Cyber Green", Color(0xFF39FF6A), Color(0xFF00FFA8), Color(0xFF050A06), Color(0xFF0D1A10), Color(0xFFD8FFE0)),
    Ice(3, "Ice Neon", Color(0xFF29D9FF), Color(0xFF4D7DFF), Color(0xFF04101A), Color(0xFF0B2133), Color(0xFFE3F8FF));

    companion object {
        fun of(id: Int) = entries.firstOrNull { it.id == id } ?: Violet
    }
}

@Composable
fun ChannelPlayerTheme(content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as android.app.Application
    val id by app.container.prefs.theme.collectAsStateWithLifecycle()
    val t = NeonTheme.of(id)
    val scheme = darkColorScheme(
        primary = t.accent,
        onPrimary = t.background,
        primaryContainer = t.accent.copy(alpha = 0.25f),
        onPrimaryContainer = t.text,
        secondary = t.accent2,
        onSecondary = t.background,
        secondaryContainer = t.accent2.copy(alpha = 0.22f),
        onSecondaryContainer = t.text,
        tertiary = t.accent2,
        background = t.background,
        onBackground = t.text,
        surface = t.background,
        onSurface = t.text,
        surfaceVariant = t.surface,
        onSurfaceVariant = t.text.copy(alpha = 0.7f),
        surfaceContainer = t.surface,
        surfaceContainerLow = t.surface,
        surfaceContainerHigh = t.surface,
        surfaceContainerHighest = t.surface,
        surfaceContainerLowest = t.background,
        outline = t.accent.copy(alpha = 0.5f),
        outlineVariant = t.accent.copy(alpha = 0.25f),
        scrim = Color.Black,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
