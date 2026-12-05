package com.personal.ytmrs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import coil.compose.AsyncImage
import kotlin.math.abs

private enum class View { Cover, Lyrics, Queue, Related }

/** What the screens show of the player, read again after each of its events. */
data class PlayerState(
    val item: MediaItem? = null,
    val index: Int = 0,
    val queue: List<MediaItem> = emptyList(),
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val error: String? = null,
)

private fun Player.snapshot() = PlayerState(
    item = currentMediaItem,
    index = currentMediaItemIndex,
    queue = List(mediaItemCount) { getMediaItemAt(it) },
    playing = playWhenReady && playbackState != Player.STATE_ENDED,
    buffering = playbackState == Player.STATE_BUFFERING,
    shuffle = shuffleModeEnabled,
    repeat = repeatMode,
    error = playerError?.let { e: PlaybackException -> e.cause?.message ?: e.message },
)

@Composable
fun rememberPlayerState(player: Player?): PlayerState {
    var state by remember { mutableStateOf(PlayerState()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                state = p.snapshot()
            }
        }
        player?.addListener(listener)
        state = player?.snapshot() ?: PlayerState()
        onDispose { player?.removeListener(listener) }
    }
    return state
}

private fun toggle(player: Player, playing: Boolean) {
    if (playing) {
        player.pause()
        return
    }
    if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
    player.prepare()
    player.play()
}

/** Skips to the next song and plays it, even when it was paused. */
private fun skipNext(player: Player) {
    if (!player.hasNextMediaItem()) return
    player.seekToNextMediaItem()
    player.prepare()
    player.play()
}

/** Goes back (to the start of this song if it has played a while) and plays, even when paused. */
private fun skipPrevious(player: Player) {
    player.seekToPrevious()
    player.prepare()
    player.play()
}

/** YouTube's thumbnail addresses name their size: ask for a big one. */
private fun large(url: String?) = url?.replace(Regex("=w\\d+-h\\d+"), "=w720-h720")

@Composable
fun MiniPlayer(player: Player, state: PlayerState, onOpen: () -> Unit) {
    val item = state.item ?: return
    val data = item.mediaMetadata
    val progress = rememberProgress(player, item.mediaId)
    // Swiping the song left skips to the next one, right goes back to the previous one.
    var drag by remember { mutableFloatStateOf(0f) }
    val reach = with(LocalDensity.current) { 72.dp.toPx() }
    Surface(tonalElevation = 4.dp) {
      Column(
        Modifier.pointerInput(player) {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = {
                    if (drag < -reach) skipNext(player) else if (drag > reach) skipPrevious(player)
                    drag = 0f
                },
                onDragCancel = { drag = 0f },
            ) { _, amount -> drag += amount }
        },
      ) {
        SeekBar(player, progress, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp))
        Row(Modifier.offset { IntOffset(drag.roundToInt(), 0) }.fillMaxWidth().clickable(onClick = onOpen).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(data.artworkUri, null, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(data.title?.toString().orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(data.artist?.toString().orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            LikeButton(item.toSong())
            IconButton(onClick = { toggle(player, state.playing) }) {
                Icon(if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Reproducir o pausar")
            }
            IconButton(onClick = { skipNext(player) }) { Icon(Icons.Filled.SkipNext, "Siguiente") }
        }
      }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    player: Player,
    state: PlayerState,
    onRadio: (List<Song>, Int) -> Unit,
    onOpenList: (Song) -> Unit,
    onClose: () -> Unit,
) {
    val item = state.item ?: return
    val data = item.mediaMetadata
    val progress = rememberProgress(player, item.mediaId)
    var view by remember { mutableStateOf(View.Cover) }
    val lyrics = rememberLyrics(item.mediaId, data.title?.toString().orEmpty(), data.artist?.toString().orEmpty(), progress.duration)

    // Pulling the queue down past its first song closes the queue.
    val pull = remember { floatArrayOf(0f) }
    val closeQueue = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f) pull[0] = 0f
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    pull[0] += available.y
                    if (pull[0] > 160f) {
                        pull[0] = 0f
                        view = View.Cover
                    }
                }
                return Offset.Zero
            }
        }
    }

    // On the lyrics, pulling down goes back to the cover; scrolling up still moves the lyrics.
    val lyricsPull = remember { floatArrayOf(0f) }
    val closeLyrics = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y < 0f) {
                    lyricsPull[0] = 0f
                } else if (available.y > 0f) {
                    lyricsPull[0] += available.y
                    if (lyricsPull[0] > 140f) {
                        lyricsPull[0] = 0f
                        view = View.Cover
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                lyricsPull[0] = 0f
                return Velocity.Zero
            }
        }
    }

    // Back leaves the queue or the lyrics before it leaves the player.
    BackHandler(enabled = view != View.Cover) { view = View.Cover }

    // The cover's colour fades down the screen.
    val tint = rememberTint(data.artworkUri?.toString().orEmpty(), MaterialTheme.colorScheme.surface)
    val glow = Brush.verticalGradient(listOf(tint, MaterialTheme.colorScheme.surface))

    // A Surface takes the touches, so none reach the search screen underneath.
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().background(glow).safeDrawingPadding().padding(horizontal = 24.dp)
                // Swipes: up opens the queue, down goes back (the cover first, then out of the
                // player), left skips to the next song and right returns to the previous one.
                .pointerInput(view) {
                    val reach = 72.dp.toPx()
                    var dx = 0f
                    var dy = 0f
                    detectDragGestures(
                        onDragStart = {
                            dx = 0f
                            dy = 0f
                        },
                        onDrag = { _, drag ->
                            dx += drag.x
                            dy += drag.y
                        },
                        onDragEnd = {
                            if (abs(dx) > abs(dy)) {
                                if (dx < -reach) {
                                    skipNext(player)
                                } else if (dx > reach) {
                                    skipPrevious(player)
                                }
                            } else if (dy < -reach) {
                                view = View.Queue
                            } else if (dy > reach) {
                                if (view == View.Cover) onClose() else view = View.Cover
                            }
                        },
                    )
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, "Cerrar") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LikeButton(item.toSong())
                    MoreButton(item.toSong())
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf(View.Queue to "Cola", View.Lyrics to "Letra", View.Related to "Relacionados").forEach { (target, name) ->
                    TextButton(onClick = { view = if (view == target) View.Cover else target }) {
                        Text(if (view == target) "Carátula" else name)
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (view == View.Lyrics) {
                    LyricsView(lyrics, progress.position, Modifier.nestedScroll(closeLyrics)) {
                        progress.position = it
                        player.seekTo(it)
                    }
                } else if (view == View.Related) {
                    val id = item.mediaId
                    LoadedShelves(id, { Core.related(id) }, true, onRadio, onOpenList)
                } else if (view == View.Queue) {
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, state.index - 1))
                    val upcoming = state.queue.size - state.index - 1
                    val drag = remember { DragState() }
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (upcoming > 0) "Siguen $upcoming" else "No sigue nada",
                                Modifier.weight(1f).padding(start = 16.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = {
                                    // What follows is taken out, and the radio no longer fills it again.
                                    Autoplay.stop()
                                    player.removeMediaItems(state.index + 1, state.queue.size)
                                },
                                enabled = upcoming > 0,
                            ) { Text("Limpiar lo que sigue") }
                        }
                        LazyColumn(Modifier.weight(1f).nestedScroll(closeQueue), state = listState) {
                            items(state.queue.size) { i ->
                                val m = state.queue[i].mediaMetadata
                                val color = if (i == state.index) MaterialTheme.colorScheme.primary else Color.Unspecified
                                ListItem(
                                    headlineContent = { Text(m.title?.toString().orEmpty(), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    supportingContent = { Text(m.artist?.toString().orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            // Far moves without dragging across the whole queue.
                                            if (i > state.index + 1) {
                                                IconButton(onClick = { player.moveMediaItem(i, state.index + 1) }, modifier = Modifier.size(36.dp)) {
                                                    Icon(Icons.Filled.VerticalAlignTop, "Poner a continuación")
                                                }
                                            }
                                            IconButton(onClick = { player.removeMediaItem(i) }, modifier = Modifier.size(36.dp)) {
                                                Icon(Icons.Filled.Close, "Quitar de la cola")
                                            }
                                            DragHandle(drag, i, state.queue.size) { from, to -> player.moveMediaItem(from, to) }
                                        }
                                    },
                                    colors = ListItemDefaults.colors(containerColor = if (drag.from == i) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent),
                                    modifier = Modifier.draggedRow(drag, i, state.queue.size).clickable {
                                        player.seekTo(i, 0L)
                                        player.prepare()
                                        player.play()
                                    },
                                )
                            }
                        }
                    }
                } else {
                    AsyncImage(
                        large(data.artworkUri?.toString()), null,
                        Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            Text(data.title?.toString().orEmpty(), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp))
            Text(data.artist?.toString().orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (state.error != null) Text("No se pudo reproducir. Toca reproducir para reintentar.", color = MaterialTheme.colorScheme.error)
            if (state.buffering) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            SeekBar(player, progress, Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                val on = MaterialTheme.colorScheme.primary
                val off = MaterialTheme.colorScheme.onSurfaceVariant
                IconButton(onClick = { player.shuffleModeEnabled = !state.shuffle }) {
                    Icon(Icons.Filled.Shuffle, "Aleatorio", tint = if (state.shuffle) on else off)
                }
                IconButton(onClick = { skipPrevious(player) }) { Icon(Icons.Filled.SkipPrevious, "Anterior", Modifier.size(36.dp)) }
                FilledIconButton(onClick = { toggle(player, state.playing) }, modifier = Modifier.size(72.dp)) {
                    Icon(if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Reproducir o pausar", Modifier.size(40.dp))
                }
                IconButton(onClick = { skipNext(player) }) { Icon(Icons.Filled.SkipNext, "Siguiente", Modifier.size(36.dp)) }
                IconButton(onClick = {
                    player.repeatMode = when (state.repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }) {
                    Icon(
                        if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        "Repetir",
                        tint = if (state.repeat == Player.REPEAT_MODE_OFF) off else on,
                    )
                }
            }
        }
    }
}
