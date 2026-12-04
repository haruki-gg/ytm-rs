package com.personal.ytmrs

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF63D9C4),
                    onPrimary = Color(0xFF00382F),
                    secondaryContainer = Color(0xFF1F4A43),
                    background = Color(0xFF0E1214),
                    surface = Color(0xFF0E1214),
                ),
            ) {
                Surface(Modifier.fillMaxSize()) { App(controller) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener({ if (!pending.isCancelled) controller = pending.get() }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        super.onStop()
    }
}

private fun Song.toMediaItem() = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(subtitle)
            .setArtworkUri(if (thumbnail.isEmpty()) null else Uri.parse(thumbnail)).build(),
    )
    .build()

@Composable
fun SongRow(song: Song, enabled: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(52.dp)) },
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(player: MediaController?) {
    var query by remember { mutableStateOf("") }
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>("Busca una canción, artista o video") }
    val now = rememberPlayerState(player)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val library = remember { LibraryState() }
    val home = remember { HomeState() }

    fun playList(list: List<Song>, index: Int) {
        message = null
        player?.run {
            setMediaItems(list.map { it.toMediaItem() }, index, 0L)
            prepare()
            play()
        }
    }

    LaunchedEffect(now.error) {
        now.error?.let { message = "No se pudo reproducir: $it" }
    }

    fun search() {
        if (query.isBlank() || loading) return
        focus.clearFocus()
        loading = true
        message = null
        scope.launch {
            try {
                songs = withContext(Dispatchers.IO) { Core.songs(query) }
                if (songs.isEmpty()) message = "Sin resultados"
            } catch (e: Exception) {
                message = "Error: ${e.message}"
            }
            loading = false
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.weight(1f)) {
            if (tab == 0) {
                // The search tab shows playback errors; here they go above the page.
                now.error?.let { Text("No se pudo reproducir: $it", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, maxLines = 3) }
                Home(home, player != null, ::playList)
            } else if (tab == 1) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Buscar en YouTube Music") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(songs) { index, song ->
                        SongRow(song, enabled = player != null) { playList(songs, index) }
                    }
                }
            } else {
                Library(library, player != null, ::playList)
            }
        }
        if (player != null && now.item != null) MiniPlayer(player, now) { expanded = true }
        // The column already keeps clear of the system's bars.
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            listOf("Inicio" to Icons.Filled.Home, "Buscar" to Icons.Filled.Search, "Biblioteca" to Icons.Filled.LibraryMusic).forEachIndexed { i, (name, icon) ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, null) }, label = { Text(name) })
            }
        }
    }

    if (expanded && player != null && now.item != null) {
        BackHandler { expanded = false }
        PlayerScreen(player, now) { expanded = false }
    }
}
