package com.personal.ytmrs

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
            MaterialTheme(colorScheme = darkColorScheme()) {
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
private fun App(player: MediaController?) {
    var query by remember { mutableStateOf("") }
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>("Busca una canción") }
    var title by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                title = p.mediaMetadata.title?.toString().orEmpty()
                playing = p.playWhenReady
            }

            override fun onPlayerError(error: PlaybackException) {
                message = "No se pudo reproducir: ${error.cause?.message ?: error.message}"
            }
        }
        player?.let {
            it.addListener(listener)
            title = it.mediaMetadata.title?.toString().orEmpty()
            playing = it.playWhenReady
        }
        onDispose { player?.removeListener(listener) }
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
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(52.dp)) },
                    modifier = Modifier.clickable(enabled = player != null) {
                        message = null
                        player?.run {
                            setMediaItems(songs.map { it.toMediaItem() }, index, 0L)
                            prepare()
                            play()
                        }
                    },
                )
            }
        }
        if (player != null && title.isNotEmpty()) {
            Surface(tonalElevation = 4.dp) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { player.seekToPrevious() }) { Text("⏮") }
                    TextButton(onClick = {
                        if (playing) {
                            player.pause()
                        } else {
                            player.prepare()
                            player.play()
                        }
                    }) { Text(if (playing) "⏸" else "▶") }
                    TextButton(onClick = { player.seekToNext() }) { Text("⏭") }
                }
            }
        }
    }
}
