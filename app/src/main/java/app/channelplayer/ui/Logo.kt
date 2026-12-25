package app.channelplayer.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

private data class LogoFace(val icon: androidx.compose.ui.graphics.vector.ImageVector, val colors: List<Color>)

private val faces = listOf(
    LogoFace(Icons.Default.MusicNote, listOf(Color(0xFF7209B7), Color(0xFFF72585))),
    LogoFace(Icons.Default.PlayArrow, listOf(Color(0xFFF72585), Color(0xFFFF9E00))),
    LogoFace(Icons.Default.Image, listOf(Color(0xFF4CC9F0), Color(0xFF4361EE))),
)

/**
 * The app's logo: music, video and photo tiles revolving, each coming to the front for about two
 * seconds. Tapping it spins them fast with a burst of sparks; [onLand] gets the tile that ends in
 * front (0 music, 1 video, 2 photo).
 */
@Composable
fun RevolvingLogo(size: Dp, onLand: ((Int) -> Unit)? = null) {
    val phase = remember { Animatable(0f) }
    val sparks = remember { Animatable(1f) }
    var spinning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(spinning) {
        if (spinning) return@LaunchedEffect
        while (true) {
            delay(1_500)
            phase.animateTo(floor(phase.value) + 1f, tween(550, easing = FastOutSlowInEasing))
        }
    }
    Box(
        Modifier
            .size(size)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = onLand != null) {
                if (spinning) return@clickable
                spinning = true
                scope.launch {
                    launch { sparks.snapTo(0f); sparks.animateTo(1f, tween(900, easing = LinearEasing)) }
                    val turns = 6 + (0..2).random()
                    phase.animateTo(floor(phase.value) + turns, tween(1_100, easing = FastOutSlowInEasing))
                    spinning = false
                    onLand?.invoke(frontIndex(phase.value))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        faces.forEachIndexed { i, f ->
            // Each tile sits on a circle; the one at angle 0 is in front.
            val angle = ((i - phase.value) * 2.0 * PI / 3.0)
            val depth = cos(angle).toFloat()           // 1 front, -0.5 back
            val x = sin(angle).toFloat()
            val scale = 0.62f + 0.38f * ((depth + 0.5f) / 1.5f)
            Box(
                Modifier
                    .zIndex(depth)
                    .graphicsLayer {
                        translationX = x * size.toPx() * 0.26f
                        translationY = -(1f - depth) * size.toPx() * 0.06f
                        scaleX = scale; scaleY = scale
                        alpha = 0.55f + 0.45f * ((depth + 0.5f) / 1.5f)
                    }
                    .size(size * 0.62f)
                    .shadow(if (depth > 0.9f) 10.dp else 2.dp, RoundedCornerShape(size * 0.16f), ambientColor = f.colors[1], spotColor = f.colors[1])
                    .clip(RoundedCornerShape(size * 0.16f))
                    .background(Brush.linearGradient(f.colors)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(f.icon, null, tint = Color.White, modifier = Modifier.fillMaxSize().padding(size * 0.1f))
            }
        }
        if (sparks.value < 1f) {
            val t = sparks.value
            Canvas(Modifier.size(size * 1.6f).zIndex(5f)) {
                val c = Offset(this.size.width / 2, this.size.height / 2)
                val colors = faces.flatMap { it.colors }
                for (k in 0 until 24) {
                    val a = k * (2 * PI / 24) + k * 0.37
                    val r = this.size.minDimension * 0.5f * t * (0.6f + (k % 5) * 0.1f)
                    val p = Offset(c.x + (cos(a) * r).toFloat(), c.y + (sin(a) * r).toFloat())
                    drawCircle(colors[k % colors.size].copy(alpha = 1f - t), radius = (1f - t) * 7f + 1.5f, center = p)
                    drawCircle(Color.White.copy(alpha = (1f - t) * 0.8f), radius = (1f - t) * 2.5f + 0.5f, center = p)
                }
            }
        }
    }
}

private fun frontIndex(phase: Float): Int = ((phase.roundToInt() % 3) + 3) % 3
