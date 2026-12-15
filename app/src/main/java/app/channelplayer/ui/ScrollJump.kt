package app.channelplayer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Two small buttons, "to the top" and "to the end", that appear while a long list is scrolled
 * and fade out a few seconds after it stops. Place it inside a Box over the list.
 */
@Composable
fun ScrollJumpButtons(state: LazyListState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    ScrollJumpButtons(
        scrolling = state.isScrollInProgress,
        long = state.layoutInfo.totalItemsCount > 20,
        canUp = state.canScrollBackward,
        canDown = state.canScrollForward,
        toTop = { scope.launch { state.scrollToItem(0) } },
        toEnd = { scope.launch { state.scrollToItem((state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } },
        modifier = modifier,
    )
}

@Composable
fun ScrollJumpButtons(state: LazyGridState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    ScrollJumpButtons(
        scrolling = state.isScrollInProgress,
        long = state.layoutInfo.totalItemsCount > 20,
        canUp = state.canScrollBackward,
        canDown = state.canScrollForward,
        toTop = { scope.launch { state.scrollToItem(0) } },
        toEnd = { scope.launch { state.scrollToItem((state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) } },
        modifier = modifier,
    )
}

@Composable
private fun ScrollJumpButtons(
    scrolling: Boolean,
    long: Boolean,
    canUp: Boolean,
    canDown: Boolean,
    toTop: () -> Unit,
    toEnd: () -> Unit,
    modifier: Modifier,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling) {
        if (scrolling) visible = true
        else { delay(2_500); visible = false }
    }
    AnimatedVisibility(visible && long, modifier = modifier.padding(12.dp), enter = fadeIn(), exit = fadeOut()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canUp) SmallFloatingActionButton(onClick = toTop) { Icon(Icons.Default.KeyboardArrowUp, "Scroll to top") }
            if (canDown) SmallFloatingActionButton(onClick = toEnd) { Icon(Icons.Default.KeyboardArrowDown, "Scroll to end") }
        }
    }
}

/** The header button that switches a gallery between grid, large and list views. */
@Composable
fun ViewModeButton(mode: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.IconButton(onClick = { open = true }) {
            Icon(
                when (mode) {
                    1 -> Icons.Default.ViewAgenda
                    2 -> Icons.AutoMirrored.Filled.ViewList
                    else -> Icons.Default.GridView
                },
                "View options",
            )
        }
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            listOf("Grid" to 0, "Large" to 1, "List with captions" to 2).forEach { (label, m) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { androidx.compose.material3.Text(label) },
                    onClick = { open = false; onChange(m) },
                    trailingIcon = { if (m == mode) Icon(Icons.Default.Check, null) },
                )
            }
        }
    }
}

/** Scrolls so item [index] is on screen, unless it already is. Leaves a little room above it. */
suspend fun LazyListState.reveal(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.any { it.index == index && it.offset >= 0 }) return
    scrollToItem((index - 2).coerceAtLeast(0))
}

suspend fun LazyGridState.reveal(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.any { it.index == index && it.offset.y >= 0 }) return
    // Keep one row above the item visible, so it doesn't sit flush against the header.
    val perRow = layoutInfo.visibleItemsInfo.map { it.row }.let { rows -> if (rows.isEmpty()) 1 else layoutInfo.visibleItemsInfo.count { it.row == rows.first() + 1 }.coerceAtLeast(1) }
    scrollToItem((index - perRow).coerceAtLeast(0))
}
