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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture

/** Whether the queue keeps filling itself with similar songs when it runs low. */
object Autoplay {
    var on = false
}

class MainActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.init(this)
        Downloads.init(this)
        SpotifyAuth.init(this)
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
fun SongRow(song: Song, enabled: Boolean, menu: Boolean = true, from: PlaylistRef? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
        trailingContent = if (menu) ({ MoreButton(song, from) }) else null,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(player: MediaController?) {
    val now = rememberPlayerState(player)
    var expanded by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val library = remember { LibraryState() }
    val home = remember { HomeState() }
    val search = remember { SearchState() }
    val downloads = remember { DownloadsState() }

    // Which songs are liked, so the thumb shows right in every menu.
    LaunchedEffect(Unit) {
        if (!Account.signedIn()) return@LaunchedEffect
        try {
            Store.syncLikes(withContext(Dispatchers.IO) { Core.account("LM") })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The menus just start without the thumb marked.
        }
    }

    val scope = rememberCoroutineScope()
    val busy = remember { booleanArrayOf(false) }

    fun playList(list: List<Song>, index: Int) {
        // A playlist or album plays as it is; the callers that want radio turn this on afterwards.
        Autoplay.on = false
        player?.run {
            setMediaItems(list.map { it.toMediaItem() }, index, 0L)
            prepare()
            play()
        }
    }

    /** Adds a song to the queue, right after the current one or at its end. */
    fun enqueue(song: Song, next: Boolean) {
        player?.run {
            if (mediaItemCount == 0) {
                playList(listOf(song), 0)
            } else if (next) {
                addMediaItem(currentMediaItemIndex + 1, song.toMediaItem())
            } else {
                addMediaItem(song.toMediaItem())
            }
        }
    }

    /** Adds a whole list to the queue, right after the current song or at its end. */
    fun enqueueAll(songs: List<Song>, next: Boolean) {
        if (songs.isEmpty()) return
        player?.run {
            if (mediaItemCount == 0) {
                playList(songs, 0)
            } else if (next) {
                addMediaItems(currentMediaItemIndex + 1, songs.map { it.toMediaItem() })
            } else {
                addMediaItems(songs.map { it.toMediaItem() })
            }
        }
    }

    /** Radio: when the queue runs low, adds songs similar to the last ones queued. It has no end. */
    fun extend() {
        val p = player ?: return
        if (!Autoplay.on || busy[0] || p.mediaItemCount == 0) return
        if (p.mediaItemCount - p.currentMediaItemIndex > 4) return
        busy[0] = true
        val seeds = (p.mediaItemCount - 1 downTo maxOf(0, p.mediaItemCount - 3)).map { p.getMediaItemAt(it).mediaId }
        scope.launch {
            try {
                for (seed in seeds) {
                    val mix = withContext(Dispatchers.IO) { Core.songInfo(seed) }.mix
                    val have = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
                    val more = mix.filter { it.id !in have && Store.recommended(it) }
                    if (more.isNotEmpty()) {
                        p.addMediaItems(more.map { it.toMediaItem() })
                        break
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // No connection, or the controller is gone: the next song change tries again.
            }
            busy[0] = false
        }
    }

    /** A song picked outside a playlist: it plays at once, then similar songs and the rest of its row, without end. */
    fun playRadio(list: List<Song>, index: Int) {
        val song = list.getOrNull(index) ?: return
        playList(listOf(song), 0)
        Autoplay.on = true
        val rest = list.filterIndexed { i, s -> i > index && s.id != song.id }
        busy[0] = true
        scope.launch {
            try {
                val mix = withContext(Dispatchers.IO) { Core.songInfo(song.id) }.mix.filter { Store.recommended(it) }
                val seen = mutableSetOf(song.id)
                val queue = mutableListOf<Song>()
                val similar = mix.iterator()
                val row = rest.iterator()
                // One similar song, one from the row, and so on.
                while (similar.hasNext() || row.hasNext()) {
                    if (similar.hasNext()) {
                        val next = similar.next()
                        if (seen.add(next.id)) queue.add(next)
                    }
                    if (row.hasNext()) {
                        val next = row.next()
                        if (seen.add(next.id)) queue.add(next)
                    }
                }
                val p = player
                // Still the same song: nothing else was picked in the meantime.
                if (p != null && Autoplay.on && p.mediaItemCount > 0 && p.getMediaItemAt(0).mediaId == song.id) {
                    p.addMediaItems(queue.map { it.toMediaItem() })
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the mix it plays the song and tries again when the queue runs low.
            }
            busy[0] = false
            extend()
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Skipping while paused (from the notification or a headset too) starts the song.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) player?.play()
                mediaItem?.let {
                    val data = it.mediaMetadata
                    Store.played(Song(it.mediaId, data.title?.toString().orEmpty(), data.artist?.toString().orEmpty(), data.artworkUri?.toString().orEmpty()))
                }
                extend()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) extend()
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.weight(1f)) {
            now.error?.let { Text("No se pudo reproducir: $it", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, maxLines = 3) }
            when (tab) {
                0 -> Home(home, player != null, ::playList, ::enqueueAll, ::playRadio)
                1 -> SearchScreen(search, player != null, ::playList, ::playRadio)
                2 -> Library(library, player != null, ::playList, ::enqueueAll)
                else -> DownloadsScreen(downloads, player != null, ::playList, ::enqueueAll)
            }
        }
        if (player != null && now.item != null) MiniPlayer(player, now) { expanded = true }
        // The column already keeps clear of the system's bars.
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            listOf("Inicio" to Icons.Filled.Home, "Buscar" to Icons.Filled.Search, "Biblioteca" to Icons.Filled.LibraryMusic, "Descargas" to Icons.Filled.Download).forEachIndexed { i, (name, icon) ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, null) }, label = { Text(name) })
            }
        }
    }

    if (expanded && player != null && now.item != null) {
        BackHandler { expanded = false }
        PlayerScreen(player, now) { expanded = false }
    }

    SongMenu.song?.let { song ->
        SongSheet(
            song, player != null, ::playList, { enqueue(it, true) }, { enqueue(it, false) },
            onArtist = {
                search.openArtist(it.id)
                tab = 1
                expanded = false
            },
            onAlbum = { album, from ->
                home.songs = null
                home.error = null
                home.open = Song(album.id, album.name, "", from.thumbnail)
                tab = 0
                expanded = false
            },
        )
    }
}
