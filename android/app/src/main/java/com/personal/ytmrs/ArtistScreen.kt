package com.personal.ytmrs

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An artist's profile open on some screen, kept while another tab is shown. */
class ArtistState {
    var id by mutableStateOf<String?>(null)
        private set
    var page by mutableStateOf<Artist?>(null)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
    /** An album or playlist opened from the profile. */
    val list = OpenList()

    fun open(id: String) {
        list.close()
        page = null
        error = null
        this.id = id
    }

    fun close() {
        list.close()
        page = null
        error = null
        id = null
    }
}

@Composable
fun ArtistScreen(state: ArtistState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit, onRadio: (List<Song>, Int) -> Unit) {
    val id = state.id ?: return
    if (state.list.list != null) {
        ListScreen(state.list, canPlay, onPlay, onEnqueue)
        return
    }
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember(id) { mutableStateOf(false) }

    BackHandler { state.close() }
    LaunchedEffect(id, state.attempt, state.page == null) {
        if (state.page != null) return@LaunchedEffect
        state.error = null
        try {
            state.page = withContext(Dispatchers.IO) { Core.artist(id) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    fun follow(artist: Artist) {
        val channel = artist.channelId ?: return
        if (!Account.signedIn()) {
            Toast.makeText(app, "Inicia sesión en Biblioteca para seguir artistas", Toast.LENGTH_LONG).show()
            return
        }
        if (busy) return
        busy = true
        val on = !artist.subscribed
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Core.change(if (on) "follow" else "unfollow", channel) }
                state.page = state.page?.copy(subscribed = on)
                LibraryEvents.bump()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(app, e.message ?: "No se pudo", Toast.LENGTH_LONG).show()
            }
            busy = false
        }
    }

    val page = state.page
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { state.close() }) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text(page?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        }
        state.error?.let {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { state.attempt++ }) { Text("Reintentar") }
        }
        if (page == null && state.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
            if (page != null) {
                item {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(page.thumbnail, null, Modifier.size(180.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        Text(page.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        if (page.listeners.isNotEmpty()) Text(page.listeners, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (page.channelId != null) {
                            OutlinedButton(onClick = { follow(page) }, enabled = !busy, modifier = Modifier.padding(top = 8.dp)) {
                                Text(if (page.subscribed) "Siguiendo" else "Seguir")
                            }
                        }
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { onPlay(page.songs, 0); Autoplay.on = true }, enabled = canPlay && page.songs.isNotEmpty()) { Text("Reproducir") }
                            page.allSongs?.let { all ->
                                OutlinedButton(onClick = { state.list.open(Song(all, "Canciones de ${page.name}", "", page.thumbnail)) }) { Text("Todas las canciones") }
                            }
                        }
                    }
                }
                if (page.songs.isNotEmpty()) item { Heading("Populares") }
                itemsIndexed(page.songs) { i, song -> ResultRow(song, canPlay) { onRadio(page.songs, i) } }
                items(page.sections) { section ->
                    Heading(section.title)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(section.items) { item ->
                            Cover(item.song, if (item.isList) null else ({ SongMenu.song = item.song })) {
                                if (item.isList) state.list.open(item.song) else if (canPlay) onRadio(listOf(item.song), 0)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}
