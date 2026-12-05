package com.personal.ytmrs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Kept while another tab is shown. */
class DownloadsState {
    var open by mutableStateOf<Song?>(null)
    var query by mutableStateOf("")
    var byName by mutableStateOf(false)
}

private val SINGLES_LIST = Song(SINGLES, "Canciones descargadas", "", "")

@Composable
private fun Art(url: String) {
    if (url.isEmpty()) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A363C)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MusicNote, null, tint = Color.White.copy(alpha = 0.8f))
        }
    } else {
        AsyncImage(url, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
    }
}

private fun count(n: Int) = if (n == 1) "1 canción" else "$n canciones"

/** What is on the phone: downloaded playlists, and songs downloaded on their own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(state: DownloadsState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit) {
    val open = state.open
    if (open != null) {
        val songs = if (open.id == SINGLES) Store.downloads else Store.savedLists.firstOrNull { it.list.id == open.id }?.songs.orEmpty()
        BackHandler { state.open = null }
        PlaylistPage(
            list = open,
            songs = songs,
            error = null,
            canPlay = canPlay,
            onPlay = onPlay,
            onEnqueue = onEnqueue,
            onBack = { state.open = null },
            onRefresh = {},
            onRemoved = {},
            offline = true,
        )
        return
    }

    var confirm by remember { mutableStateOf<SavedList?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // The audio kept from what was played lately (Cache.kt).
    var cached by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(Unit) { cached = withContext(Dispatchers.IO) { runCatching { AudioCache.size(context) }.getOrDefault(0L) } }
    val scope = rememberCoroutineScope()
    val working = Downloads.lists.values.toList()
    val transparent = ListItemDefaults.colors(containerColor = Color.Transparent)

    Column(Modifier.fillMaxSize()) {
        Text(
            "Descargas",
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        if (working.isEmpty() && Downloads.queued.isEmpty() && Store.downloads.isEmpty() && Store.savedLists.isEmpty()) {
            Text(
                "Aún no hay descargas. Usa “Descargar” en el menú de una playlist o de una canción.",
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (Store.savedLists.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = { state.query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Buscar playlists") },
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(selected = state.byName, onClick = { state.byName = !state.byName }, label = { Text("A–Z") })
            }
        }
        val needle = if (Store.savedLists.isEmpty()) "" else state.query.trim()
        val savedShown = Store.savedLists
            .filter { needle.isEmpty() || it.list.title.contains(needle, ignoreCase = true) }
            .let { all -> if (state.byName) all.sortedBy { it.list.title.lowercase() } else all }
        LazyColumn(Modifier.weight(1f)) {
            items(Downloads.queued) { song ->
                val running = song.id in Downloads.active
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(if (running) "Descargando ${Downloads.progress[song.id] ?: 0}%" else "En espera de conexión o Wi-Fi") },
                    leadingContent = { Art(song.thumbnail) },
                    trailingContent = { IconButton(onClick = { Downloads.cancelSong(song.id) }) { Icon(Icons.Filled.Close, "Cancelar descarga") } },
                    colors = transparent,
                )
            }
            items(working) { job ->
                ListItem(
                    headlineContent = { Text(job.list.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text("Descargando ${job.done} de ${job.total}")
                            LinearProgressIndicator(progress = { job.done.toFloat() / job.total }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    },
                    leadingContent = { Art(job.list.thumbnail) },
                    trailingContent = { IconButton(onClick = { Downloads.cancelList(job.list.id) }) { Icon(Icons.Filled.Close, "Cancelar descarga") } },
                    colors = transparent,
                )
            }
            if (Store.downloads.isNotEmpty()) {
                item {
                    ListItem(
                        headlineContent = { Text("Canciones descargadas") },
                        supportingContent = { Text(count(Store.downloads.size)) },
                        leadingContent = { Art("") },
                        colors = transparent,
                        modifier = Modifier.clickable { state.open = SINGLES_LIST },
                    )
                }
            }
            if (cached > 0) {
                item {
                    ListItem(
                        headlineContent = { Text("Caché de audio") },
                        supportingContent = { Text("${cached / (1024 * 1024)} MB de canciones escuchadas, para volver a oírlas sin gastar datos") },
                        leadingContent = { Art("") },
                        trailingContent = {
                            TextButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { AudioCache.clear(context) }
                                    cached = withContext(Dispatchers.IO) { runCatching { AudioCache.size(context) }.getOrDefault(0L) }
                                }
                            }) { Text("Borrar") }
                        },
                        colors = transparent,
                    )
                }
            }
            items(savedShown) { saved ->
                ListItem(
                    headlineContent = { Text(saved.list.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(count(saved.songs.size)) },
                    leadingContent = { Art(saved.list.thumbnail) },
                    trailingContent = { IconButton(onClick = { confirm = saved }) { Icon(Icons.Filled.Delete, "Eliminar descarga") } },
                    colors = transparent,
                    modifier = Modifier.clickable { state.open = saved.list },
                )
            }
        }
    }

    confirm?.let { item ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("¿Eliminar descarga?") },
            text = { Text("Se borrará “${item.list.title}” de este teléfono.") },
            confirmButton = {
                TextButton(onClick = {
                    Downloads.removeList(item.list.id)
                    confirm = null
                }) { Text("Eliminar") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }
}
