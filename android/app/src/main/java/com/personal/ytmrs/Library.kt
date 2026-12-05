package com.personal.ytmrs

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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

private const val PLAYLISTS = 0
private const val ALBUMS = 1
private const val ARTISTS = 2
private val TABS = listOf("Playlists", "Álbumes", "Artistas")

/** Kept while another tab is shown. */
class LibraryState {
    var signedIn by mutableStateOf(Account.signedIn())
    var tab by mutableIntStateOf(PLAYLISTS)
    /** What each tab has read so far. */
    var rows by mutableStateOf(emptyMap<Int, List<Song>>())
    var byName by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
    var importing by mutableStateOf(false)
    var history by mutableStateOf(false)
    var settings by mutableStateOf(false)
    var summary by mutableStateOf(false)
    /** What is typed to find something in the library. */
    var query by mutableStateOf("")
    val list = OpenList()
    val artist = ArtistState()
    var knownVersion = 0

    fun reset() {
        rows = emptyMap()
        list.close()
        artist.close()
        error = null
        SavedLibrary.clear()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Library(state: LibraryState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit, onRadio: (List<Song>, Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        state.reset()
        state.signedIn = Account.signedIn()
    }

    if (state.importing) {
        BackHandler { state.importing = false }
        SpotifyScreen(onBack = { state.importing = false })
        return
    }
    if (state.summary) {
        BackHandler { state.summary = false }
        StatsScreen(canPlay, onPlay, onBack = { state.summary = false })
        return
    }
    if (state.settings) {
        BackHandler { state.settings = false }
        SettingsScreen(onBack = { state.settings = false })
        return
    }
    if (state.history) {
        BackHandler { state.history = false }
        HistoryScreen(canPlay, onRadio, onBack = { state.history = false })
        return
    }

    if (!state.signedIn) {
        Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Entra con tu cuenta para ver tus me gusta, playlists, álbumes y artistas.", textAlign = TextAlign.Center)
            Button(onClick = { login.launch(Intent(context, LoginActivity::class.java)) }, modifier = Modifier.padding(top = 16.dp)) {
                Text("Iniciar sesión con Google")
            }
            Extras(state)
        }
        return
    }

    if (state.artist.id != null) {
        ArtistScreen(state.artist, canPlay, onPlay, onEnqueue, onRadio)
        return
    }
    if (state.list.list != null) {
        ListScreen(state.list, canPlay, onPlay, onEnqueue)
        return
    }

    val tab = state.tab
    LaunchedEffect(tab, state.attempt, LibraryEvents.version) {
        if (state.knownVersion != LibraryEvents.version) {
            // Something in the library changed somewhere else: read it again.
            state.knownVersion = LibraryEvents.version
            state.rows = emptyMap()
        }
        if (state.rows[tab] != null) return@LaunchedEffect
        state.error = null
        try {
            val found = withContext(Dispatchers.IO) {
                when (tab) {
                    ALBUMS -> Core.savedAlbums()
                    ARTISTS -> Core.savedArtists()
                    else -> listOf(LIKED) + Core.account().filter { it.id != LIKED.id }
                }
            }
            state.rows = state.rows + (tab to found)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Tu biblioteca", Modifier.weight(1f).padding(8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = {
                state.rows = state.rows - tab
                SavedLibrary.clear()
                state.attempt++
            }) { Text("Actualizar") }
            TextButton(onClick = {
                scope.launch {
                    Account.signOut {
                        state.reset()
                        state.signedIn = false
                    }
                }
            }) { Text("Salir") }
        }
        Extras(state)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TABS.forEachIndexed { i, name ->
                FilterChip(selected = tab == i, onClick = { state.error = null; state.tab = i }, label = { Text(name) })
            }
            FilterChip(selected = state.byName, onClick = { state.byName = !state.byName }, label = { Text("A–Z") })
        }
        OutlinedTextField(
            value = state.query,
            onValueChange = { state.query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            placeholder = { Text("Buscar en tu biblioteca") },
            trailingIcon = if (state.query.isEmpty()) null else ({ TextButton(onClick = { state.query = "" }) { Text("✕") } }),
        )
        val found = state.rows[tab]
        // Liked songs stay first however the rest is ordered.
        val sorted = found?.let { all -> if (state.byName) all.sortedWith(compareBy<Song> { it.id != LIKED.id }.thenBy { it.title.lowercase() }) else all }
        val needle = state.query.trim()
        val rows = sorted?.filter { needle.isEmpty() || it.title.contains(needle, ignoreCase = true) || it.subtitle.contains(needle, ignoreCase = true) }
        val error = state.error
        if (error != null) Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        if (rows == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (rows?.isEmpty() == true && needle.isNotEmpty()) {
            Text("Sin resultados", Modifier.padding(16.dp))
        } else if (rows?.isEmpty() == true) {
            Text(if (tab == ALBUMS) "Aún no has guardado álbumes" else "Aún no sigues artistas", Modifier.padding(16.dp))
        }
        LazyColumn(Modifier.weight(1f)) {
            items(rows.orEmpty()) { row ->
                PageRow(row, round = tab == ARTISTS) {
                    if (tab == ARTISTS) state.artist.open(row.id) else state.list.open(row)
                }
            }
        }
    }
}

/** What lives on the phone, signed in or not. */
@Composable
private fun Extras(state: LibraryState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NewPlaylistDialog(onDismiss = { naming = false }) { title ->
            naming = false
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Core.createPlaylist(title, emptyList()) }
                    SavedLibrary.clear()
                    LibraryEvents.bump()
                    Toast.makeText(context.applicationContext, "Playlist creada: $title", Toast.LENGTH_SHORT).show()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context.applicationContext, e.message ?: "No se pudo crear la playlist", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { state.history = true }) { Text("Historial") }
        TextButton(onClick = { state.summary = true }) { Text("Resumen") }
        TextButton(onClick = { state.settings = true }) { Text("Ajustes") }
        if (state.signedIn) TextButton(onClick = { naming = true }) { Text("Nueva playlist") }
        TextButton(onClick = { state.importing = true }) { Text("Importar de Spotify") }
        if (Store.hiddenSongs.isNotEmpty() || Store.hiddenArtists.isNotEmpty()) {
            TextButton(onClick = { Store.showAll() }) { Text("Mostrar ocultos") }
        }
    }
}
