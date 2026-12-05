package com.personal.ytmrs

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddToQueue
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** Adds a song to the end of the queue; null while there is no player. */
val LocalEnqueue = staticCompositionLocalOf<((Song) -> Unit)?> { null }

/** A song's row: swiping it to the right adds the song to the queue. */
@Composable
fun SwipeToQueue(song: Song, content: @Composable () -> Unit) {
    val add by rememberUpdatedState(LocalEnqueue.current)
    val current by rememberUpdatedState(song)
    var drag by remember(song.id) { mutableFloatStateOf(0f) }
    val reach = with(LocalDensity.current) { 88.dp.toPx() }
    Box(
        Modifier.pointerInput(song.id) {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = {
                    if (drag >= reach) add?.invoke(current)
                    drag = 0f
                },
                onDragCancel = { drag = 0f },
            ) { _, amount -> drag = (drag + amount).coerceIn(0f, reach * 1.4f) }
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (drag > 0f) {
            Icon(
                Icons.Filled.AddToQueue,
                null,
                Modifier.padding(start = 24.dp),
                tint = if (drag >= reach) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(Modifier.offset { IntOffset(drag.roundToInt(), 0) }) { content() }
    }
}

/** Which row of a list is being dragged, and how far. Rows must all be about as tall. */
class DragState {
    var from by mutableIntStateOf(-1)
    var offset by mutableFloatStateOf(0f)
    var height = 0f

    /** Where the dragged row would land. */
    fun target(count: Int): Int = if (from < 0 || height <= 0f || count == 0) from else (from + (offset / height).roundToInt()).coerceIn(0, count - 1)

    /** How far row [index] is drawn from its place: the others make room. */
    fun shift(index: Int, count: Int): Float {
        if (from < 0) return 0f
        if (index == from) return offset
        val to = target(count)
        return when (index) {
            in (from + 1)..to -> -height
            in to until from -> height
            else -> 0f
        }
    }

    fun reset() {
        from = -1
        offset = 0f
    }
}

fun Modifier.draggedRow(state: DragState, index: Int, count: Int): Modifier = this
    .zIndex(if (state.from == index) 1f else 0f)
    .onSizeChanged { state.height = it.height.toFloat() }
    .graphicsLayer { translationY = state.shift(index, count) }

/** The handle that drags row [index]; [onMove] gets where it was and where it was dropped. */
@Composable
fun DragHandle(state: DragState, index: Int, count: Int, onMove: (Int, Int) -> Unit) {
    val move by rememberUpdatedState(onMove)
    Icon(
        Icons.Filled.DragHandle,
        "Arrastrar para mover",
        Modifier.pointerInput(state, index, count) {
            detectDragGestures(
                onDragStart = {
                    state.reset()
                    state.from = index
                },
                onDragEnd = {
                    val from = state.from
                    val to = state.target(count)
                    state.reset()
                    if (from >= 0 && to != from) move(from, to)
                },
                onDragCancel = { state.reset() },
            ) { change, amount ->
                change.consume()
                state.offset += amount.y
            }
        }.padding(12.dp),
    )
}
