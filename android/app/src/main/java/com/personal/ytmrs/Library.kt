package com.personal.ytmrs

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LIKED = Song("LM", "Canciones que te gustan", "Playlist automática", "")

/** Kept while the other tab is shown. */
class LibraryState {
    var signedIn by mutableStateOf(Account.signedIn())
    var playlists by mutableStateOf<List<Song>?>(null)
    var open by mutableStateOf<Song?>(null)
    var songs by mutableStateOf<List<Song>?>(null)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
    var offline by mutableStateOf(false)

    fun reset() {
        playlists = null
        open = null
        songs = null
        error = null
    }
}

@Composable
fun Library(state: LibraryState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        state.reset()
        state.signedIn = Account.signedIn()
    }

    if (state.offline) {
        BackHandler { state.offline = false }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { state.offline = false }) { Text("‹ Volver") }
                Text("Descargas", style = MaterialTheme.typography.titleMedium)
            }
            if (Store.downloads.isEmpty()) Text("Aún no hay descargas", Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(Store.downloads) { i, song -> SongRow(song, enabled = canPlay) { onPlay(Store.downloads, i) } }
            }
        }
        return
    }

    if (!state.signedIn) {
        Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Entra con tu cuenta para ver tus me gusta y tus playlists.", textAlign = TextAlign.Center)
            Button(onClick = { login.launch(Intent(context, LoginActivity::class.java)) }, modifier = Modifier.padding(top = 16.dp)) {
                Text("Iniciar sesión con Google")
            }
            Extras(state)
        }
        return
    }

    val open = state.open
    LaunchedEffect(open?.id, state.attempt) {
        if (if (open == null) state.playlists != null else state.songs != null) return@LaunchedEffect
        state.error = null
        try {
            val found = withContext(Dispatchers.IO) { Core.account(open?.id) }
            if (open == null) state.playlists = listOf(LIKED) + found.filter { it.id != LIKED.id } else state.songs = found
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    fun close() {
        state.open = null
        state.songs = null
        state.error = null
    }
    if (open != null) {
        BackHandler { close() }
        PlaylistPage(
            list = open,
            songs = state.songs,
            error = state.error,
            canPlay = canPlay,
            onPlay = onPlay,
            onEnqueue = onEnqueue,
            onBack = { close() },
            onRefresh = {
                state.songs = null
                state.attempt++
            },
            onRemoved = { gone -> state.songs = state.songs?.filter { it !== gone } },
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (open != null) TextButton(onClick = { close() }) { Text("‹ Volver") }
            Text(open?.title ?: "Tu biblioteca", Modifier.weight(1f).padding(8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = {
                if (open == null) state.playlists = null else state.songs = null
                state.attempt++
            }) { Text("Actualizar") }
            if (open == null) {
                TextButton(onClick = {
                    scope.launch {
                        Account.signOut {
                            state.reset()
                            state.signedIn = false
                        }
                    }
                }) { Text("Salir") }
            }
        }
        if (open == null) Extras(state)
        val rows = if (open == null) state.playlists else state.songs
        val error = state.error
        if (error != null) Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        if (rows == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (rows?.isEmpty() == true) Text("No hay canciones", Modifier.padding(16.dp))
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(rows.orEmpty()) { i, row ->
                SongRow(row, enabled = open == null || canPlay, menu = open != null) {
                    if (open == null) {
                        state.songs = null
                        state.open = row
                    } else {
                        onPlay(rows.orEmpty(), i)
                    }
                }
            }
        }
    }
}

/** What lives on the phone, signed in or not. */
@Composable
private fun Extras(state: LibraryState) {
    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { state.offline = true }) { Text("Descargas (${Store.downloads.size})") }
        if (Store.hiddenSongs.isNotEmpty() || Store.hiddenArtists.isNotEmpty()) {
            TextButton(onClick = { Store.showAll() }) { Text("Mostrar ocultos") }
        }
    }
}
