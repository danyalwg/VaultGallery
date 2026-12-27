package com.danyal.vaultgallery

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.danyal.vaultgallery.core.GalleryLogic
import kotlinx.coroutines.launch

/** Long-press a tile, then drag to add or remove the inclusive range. */
@Composable
internal fun <T : Any> Modifier.slideSelectGrid(
    state: LazyGridState,
    orderedIds: List<T>,
    selected: Set<T>,
    onSelectionSet: (Set<T>) -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val latestSelected by rememberUpdatedState(selected)
    val latestSet by rememberUpdatedState(onSelectionSet)
    val available = remember(orderedIds) { orderedIds.toHashSet() }
    return pointerInput(state, orderedIds) {
        fun itemAt(position: Offset): T? {
            val layout = state.layoutInfo
            val y = position.y + layout.viewportStartOffset
            val key = layout.visibleItemsInfo.lastOrNull { item ->
                item.offset.x <= position.x && position.x < item.offset.x + item.size.width &&
                    item.offset.y <= y && y < item.offset.y + item.size.height
            }?.key ?: return null
            @Suppress("UNCHECKED_CAST")
            return (key as? T)?.takeIf { it in available }
        }

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val anchor = itemAt(press.position) ?: return@awaitEachGesture
            val base = latestSelected
            val selecting = anchor !in base
            var position = press.position
            var lastItem = anchor
            fun update() {
                val item = itemAt(position) ?: return
                if (item != lastItem) {
                    lastItem = item
                    latestSet(GalleryLogic.slideSelection(orderedIds, base, anchor, item, selecting))
                }
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            latestSet(GalleryLogic.slideSelection(orderedIds, base, anchor, anchor, selecting))
            val edge = 56.dp.toPx()
            val maxSpeed = 850.dp.toPx()
            val scroll = scope.launch {
                var previous = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    val elapsed = ((now - previous) / 1_000_000_000f).coerceIn(0f, .05f)
                    previous = now
                    val height = state.layoutInfo.viewportSize.height.toFloat()
                    val speed = when {
                        position.y < edge -> -((edge - position.y) / edge).coerceIn(0f, 1f)
                        position.y > height - edge -> ((position.y - (height - edge)) / edge).coerceIn(0f, 1f)
                        else -> 0f
                    }
                    if (speed != 0f && state.scrollBy(speed * maxSpeed * elapsed) != 0f) update()
                    // Layout can settle on the frame after scrollBy.
                    if (speed != 0f) update()
                }
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) {
                        latestSet(base)
                        break
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    position = change.position
                    change.consume()
                    if (!change.pressed) break
                    update()
                }
            } finally {
                scroll.cancel()
            }
        }
    }
}
