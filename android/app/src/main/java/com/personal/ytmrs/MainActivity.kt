package com.personal.ytmrs

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.withContext
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    companion object {
        /** Set by the notification: the app opens on the player. */
        const val OPEN_PLAYER = "open_player"
        /** A link opened or shared from another app. */
        const val LINK = "link"
    }

    private var future: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)
    private var openPlayer by mutableStateOf(false)
    private var link by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Store.init(this)
        Downloads.init(this)
        Downloads.resumePending()
        SpotifyAuth.init(this)
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) link = intent.getStringExtra(LINK)
        // Only a fresh start: a screen turned sideways keeps the intent that opened it.
        openPlayer = savedInstanceState == null && intent.getBooleanExtra(OPEN_PLAYER, false)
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
                Surface(Modifier.fillMaxSize()) { App(controller, openPlayer, { openPlayer = false }, link) { link = null } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(OPEN_PLAYER, false)) openPlayer = true
        intent.getStringExtra(LINK)?.let { link = it }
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

@Composable
fun SongRow(song: Song, enabled: Boolean, menu: Boolean = true, from: PlaylistRef? = null, onClick: () -> Unit) = SwipeToQueue(song) {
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
private fun App(player: MediaController?, openPlayer: Boolean, onPlayerOpened: () -> Unit, link: String?, onLinkOpened: () -> Unit) {
    val context = LocalContext.current
    val now = rememberPlayerState(player)
    var expanded by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val library = remember { LibraryState() }
    val home = remember { HomeState() }
    val search = remember { SearchState() }
    val downloads = remember { DownloadsState() }

    // Without a connection the app opens on what is on the phone.
    LaunchedEffect(Unit) {
        if (!Net.online && (Store.downloads.isNotEmpty() || Store.savedLists.isNotEmpty())) tab = 3
    }

    // From the notification: the player opens over whatever was showing.
    LaunchedEffect(openPlayer) {
        if (openPlayer) {
            expanded = true
            onPlayerOpened()
        }
    }

    // Android 13 and later show the playback notification only when allowed.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Which songs are liked, so the thumb shows right in every menu.
    LaunchedEffect(Unit) {
        if (!Account.signedIn()) return@LaunchedEffect
        try {
            val likes = withContext(Dispatchers.IO) { Core.account("LM") }
            Store.syncLikes(likes)
            Downloads.syncLiked(likes)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The menus just start without the thumb marked.
        }
    }

    fun playList(list: List<Song>, index: Int) {
        // A playlist or album plays as it is; the callers that want radio turn this on afterwards.
        Autoplay.stop()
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

    /** A song picked outside a playlist: it plays at once, then similar songs and the rest of its row, without end. */
    fun playRadio(list: List<Song>, index: Int) {
        val song = list.getOrNull(index) ?: return
        if (player == null) return
        playList(listOf(song), 0)
        Autoplay.start(song, list.filterIndexed { i, s -> i > index && s.id != song.id })
    }

    // A link from another app: a song plays, a list or an artist opens. Waits for the player.
    LaunchedEffect(link, player) {
        if (link == null || player == null) return@LaunchedEffect
        when (val target = parseLink(link)) {
            is YtLink.SongLink -> {
                val found = try {
                    withContext(Dispatchers.IO) { Core.songInfo(target.id) }.own
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                playRadio(listOf(found ?: Song(target.id, "Canción de YouTube", "", "https://i.ytimg.com/vi/${target.id}/mqdefault.jpg")), 0)
                expanded = true
            }
            is YtLink.ListLink -> {
                home.list.open(Song(target.id, "", "", ""))
                tab = 0
                expanded = false
            }
            is YtLink.ArtistLink -> {
                search.openArtist(target.id)
                tab = 1
                expanded = false
            }
            null -> Toast.makeText(context.applicationContext, "No es un enlace de YouTube que se pueda abrir", Toast.LENGTH_LONG).show()
        }
        onLinkOpened()
    }

    // Swiping a row adds its song to the end of the queue.
    val swipeAdd: ((Song) -> Unit)? = if (player == null) null else { song ->
        enqueue(song, false)
        Toast.makeText(context.applicationContext, "Agregada a la fila: ${song.title}", Toast.LENGTH_SHORT).show()
    }

    CompositionLocalProvider(LocalEnqueue provides swipeAdd) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.weight(1f)) {
            // Only while playing: a song loaded paused after a restart waits quietly for its turn.
            if (!Net.online) Text("Sin conexión: puedes escuchar tus descargas", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            now.error?.takeIf { now.playing }?.let { Text("No se pudo reproducir: $it", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, maxLines = 3) }
            when (tab) {
                0 -> Home(home, player != null, ::playList, ::enqueueAll, ::playRadio)
                1 -> SearchScreen(search, player != null, ::playList, ::enqueueAll, ::playRadio)
                2 -> Library(library, player != null, ::playList, ::enqueueAll, ::playRadio)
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
    }

    if (expanded && player != null && now.item != null) {
        BackHandler { expanded = false }
        PlayerScreen(player, now, ::playRadio, onOpenList = {
            home.list.open(it)
            tab = 0
            expanded = false
        }) { expanded = false }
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
                home.list.open(Song(album.id, album.name, "", from.thumbnail))
                tab = 0
                expanded = false
            },
        )
    }
}
