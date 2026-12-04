package com.personal.ytmrs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay

/** Where the current song is, and how long it is (0 while unknown). */
class Progress {
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
}

@Composable
fun rememberProgress(player: Player, id: String): Progress {
    // A new one for each song: the last one's values never reach the next.
    val progress = remember(id) { Progress() }
    LaunchedEffect(player, id) {
        while (true) {
            progress.position = player.currentPosition
            progress.duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            delay(250)
        }
    }
    return progress
}

private fun time(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

/** A thin seek bar with the time played and the song's length at its sides. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeekBar(player: Player, progress: Progress, modifier: Modifier = Modifier) {
    var drag by remember(progress) { mutableStateOf<Float?>(null) }
    val duration = progress.duration
    val value = drag ?: if (duration > 0) (progress.position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val style = MaterialTheme.typography.labelSmall
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(time(drag?.let { (it * duration).toLong() } ?: progress.position), style = style)
        Slider(
            value = value,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let {
                    progress.position = (it * duration).toLong()
                    player.seekTo(progress.position)
                }
                drag = null
            },
            enabled = duration > 0,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(28.dp),
            thumb = { Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary)) },
            track = {
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant)) {
                    Box(Modifier.fillMaxWidth(value).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                }
            },
        )
        Text(time(duration), style = style)
    }
}
