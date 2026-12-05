package com.personal.ytmrs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

private val PERIODS = listOf("7 días" to 7L, "30 días" to 30L, "Todo" to 0L)

/** What was listened to most, counted from this phone's history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onBack: () -> Unit) {
    var period by remember { mutableIntStateOf(1) }
    val days = PERIODS[period].second
    val since = if (days == 0L) 0L else System.currentTimeMillis() - days * 24 * 60 * 60_000L
    val plays = Store.history.filter { days == 0L || it.at >= since }
    // Each song with how many times, the most played first.
    val songs = plays.groupBy { it.song.id }.values.map { it.first().song to it.size }.sortedByDescending { it.second }.take(20)
    val artists = plays.map { it.song.artistName() }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.take(5)

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text("Tu resumen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PERIODS.forEachIndexed { i, (name, _) ->
                FilterChip(selected = period == i, onClick = { period = i }, label = { Text(name) })
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(
                    "${plays.size} reproducciones en este teléfono",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (artists.isNotEmpty()) {
                    Text("Artistas que más escuchas", Modifier.padding(horizontal = 16.dp), fontWeight = FontWeight.SemiBold)
                    artists.forEachIndexed { i, entry ->
                        Text("${i + 1}. ${entry.key} · ${entry.value}", Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }
                if (songs.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Canciones que más escuchas", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = { onPlay(songs.map { it.first }, 0) }, enabled = canPlay) { Text("Reproducir") }
                    }
                }
            }
            itemsIndexed(songs) { i, (song, times) ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${song.artistName()} · ${if (times == 1) "1 vez" else "$times veces"}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
                    trailingContent = { MoreButton(song) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(enabled = canPlay) { onPlay(songs.map { it.first }, i) },
                )
            }
        }
    }
}
