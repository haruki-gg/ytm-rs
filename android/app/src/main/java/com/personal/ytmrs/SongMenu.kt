package com.personal.ytmrs

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The song whose options are open, from whichever screen. */
object SongMenu {
    var song by mutableStateOf<Song?>(null)
    /** The playlist the song was opened from, if any: it adds "remove from playlist". */
    var from by mutableStateOf<PlaylistRef?>(null)

    fun open(song: Song, from: PlaylistRef? = null) {
        this.from = from
        this.song = song
    }
}

/** A playlist that is open; [onRemoved] is told when one of its songs is taken out. */
class PlaylistRef(val id: String, val onRemoved: (Song) -> Unit)

@Composable
fun MoreButton(song: Song, from: PlaylistRef? = null) {
    IconButton(onClick = { SongMenu.open(song, from) }) { Icon(Icons.Filled.MoreVert, "Opciones") }
}

private fun share(context: Context, song: Song) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=${song.id}")
    context.startActivity(Intent.createChooser(send, "Compartir"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongSheet(
    song: Song,
    canPlay: Boolean,
    onPlay: (List<Song>, Int) -> Unit,
    onNext: (Song) -> Unit,
    onQueue: (Song) -> Unit,
    onArtist: (Link) -> Unit,
    onAlbum: (Link, Song) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val from = SongMenu.from
    var info by remember(song.id) { mutableStateOf<SongInfo?>(null) }
    var failed by remember(song.id) { mutableStateOf<String?>(null) }
    var liked by remember(song.id) { mutableStateOf(from?.id == "LM" || Store.isLiked(song.id)) }
    var playlists by remember(song.id) { mutableStateOf<List<Song>?>(null) }
    var picking by remember(song.id) { mutableStateOf(false) }
    var naming by remember(song.id) { mutableStateOf(false) }
    var busy by remember(song.id) { mutableStateOf(false) }
    var timing by remember(song.id) { mutableStateOf(false) }
    var speeding by remember(song.id) { mutableStateOf(false) }

    fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()
    fun close() {
        SongMenu.song = null
        SongMenu.from = null
    }
    fun change(done: String, kind: String, target: String = "", setId: String = "", after: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Core.change(kind, song.id, target, setId) }
                say(done)
                after()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "No se pudo")
            }
            busy = false
        }
    }

    LaunchedEffect(song.id) {
        try {
            info = withContext(Dispatchers.IO) { Core.songInfo(song.id) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message
        }
    }

    ModalBottomSheet(onDismissRequest = { close() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(song.artistName(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = {
                change(if (liked) "Quitada de Música que te gustó" else "Agregada a Música que te gustó", if (liked) "unlike" else "like") {
                    Store.setLiked(song, !liked)
                    liked = !liked
                }
            }) { Icon(if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, "Me gusta") }
            IconButton(onClick = { close() }) { Icon(Icons.Filled.Close, "Cerrar") }
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
        if (busy || (info == null && failed == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        failed?.let { Text("Algunas opciones no están disponibles: $it", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), maxLines = 3) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (speeding) {
                Option(Icons.Filled.ArrowBack, "Volver") { speeding = false }
                listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { value ->
                    Option(if (Settings.speed == value) Icons.Filled.Check else Icons.Filled.Speed, "${value}x") {
                        Settings.chooseSpeed(value)
                        close()
                    }
                }
                return@Column
            }
            if (timing) {
                Option(Icons.Filled.ArrowBack, "Volver") { timing = false }
                listOf(5, 15, 30, 45, 60).forEach { minutes ->
                    Option(Icons.Filled.Bedtime, "En $minutes minutos") {
                        SleepTimer.after(minutes)
                        say("La música se pausará en $minutes minutos")
                        close()
                    }
                }
                Option(Icons.Filled.MusicNote, "Al terminar la canción") {
                    SleepTimer.atEndOfSong()
                    say("La música se pausará al terminar la canción")
                    close()
                }
                if (SleepTimer.endOfSong || SleepTimer.endsAt > 0L) {
                    Option(Icons.Filled.Close, "Quitar temporizador") {
                        SleepTimer.cancel()
                        close()
                    }
                }
                return@Column
            }
            if (picking) {
                Option(Icons.Filled.ArrowBack, "Volver") { picking = false }
                Option(Icons.Filled.Add, "Nueva playlist") { naming = true }
                if (naming) {
                    NewPlaylistDialog(onDismiss = { naming = false }) { title ->
                        naming = false
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Core.createPlaylist(title, listOf(song.id)) }
                                LibraryEvents.bump()
                                say("Creada “$title” con ${song.title}")
                                close()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                say(e.message ?: "No se pudo crear la playlist")
                                busy = false
                            }
                        }
                    }
                }
                if (playlists == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                playlists?.forEach { list ->
                    Option(Icons.Filled.QueueMusic, list.title) { change("Guardada en ${list.title}", "add", list.id) { close() } }
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Filled.PlaylistPlay, "Reproducir a continuación", canPlay) {
                    onNext(song)
                    close()
                }
                Tile(Icons.Filled.PlaylistAdd, "Guardar en una playlist", true) {
                    if (!Account.signedIn()) {
                        say("Inicia sesión en Biblioteca para usar esta opción")
                    } else {
                        picking = true
                        scope.launch {
                            try {
                                // Only your own take songs; Liked Music is the thumb's job.
                                playlists = withContext(Dispatchers.IO) { Core.ownPlaylists() }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                say(e.message ?: "No se pudo")
                                picking = false
                            }
                        }
                    }
                }
                Tile(Icons.Filled.Share, "Compartir", true) {
                    share(context, song)
                    close()
                }
            }
            val found = info
            Option(Icons.Filled.Radio, "Comenzar mix", canPlay && found != null) {
                onPlay(listOf(song) + found?.mix.orEmpty().filter { Store.recommended(it) }, 0)
                Autoplay.on = true
                close()
            }
            Option(Icons.Filled.AddToQueue, "Agregar a la fila", canPlay) {
                onQueue(song)
                close()
            }
            val inLibrary = found?.unsaveToken != null
            Option(
                if (inLibrary) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                if (inLibrary) "Quitar de la biblioteca" else "Guardar en la biblioteca",
                found != null,
            ) {
                val token = if (inLibrary) found?.unsaveToken else found?.saveToken
                if (!Account.signedIn()) {
                    say("Inicia sesión en Biblioteca para usar esta opción")
                } else if (token == null) {
                    say("Ya está guardada o YouTube no permite guardarla")
                } else {
                    change(if (inLibrary) "Quitada de tu biblioteca" else "Guardada en tu biblioteca", if (inLibrary) "unsave" else "save", token) { close() }
                }
            }
            // Only in a playlist that is the account's own: Liked Music is the thumb's job.
            if (from != null && (from.id == "LM" || song.setId != null)) {
                Option(Icons.Filled.Delete, "Quitar de la playlist") {
                    if (from.id == "LM") {
                        change("Quitada de Música que te gustó", "unlike") { Store.setLiked(song, false); from.onRemoved(song); close() }
                    } else {
                        change("Quitada de la playlist", "remove", from.id, song.setId.orEmpty()) { from.onRemoved(song); close() }
                    }
                }
            }
            val saved = Store.downloads.any { it.id == song.id }
            val loading = song.id in Downloads.active
            Option(
                if (saved) Icons.Filled.Delete else Icons.Filled.Download,
                if (saved) "Eliminar descarga" else if (loading) "Descargando…" else "Descargar",
                !loading,
            ) {
                if (saved) Downloads.remove(song) else Downloads.start(app, song)
                close()
            }
            Option(Icons.Filled.Album, "Ir al álbum", found?.album != null) {
                found?.album?.let { onAlbum(it, song) }
                close()
            }
            Option(Icons.Filled.Person, "Ir al artista", found?.artist != null) {
                found?.artist?.let { onArtist(it) }
                close()
            }
            Option(Icons.Filled.PushPin, if (Store.pinned(song.id)) "Quitar de Accesos directos" else "Fijar en Accesos directos") {
                Store.togglePin(song)
                close()
            }
            Option(Icons.Filled.Bedtime, SleepTimer.label()) { timing = true }
            Option(Icons.Filled.Speed, "Velocidad: ${Settings.speed}x") { speeding = true }
            Option(Icons.Filled.Block, "No me interesa") {
                Store.hideSong(song.id)
                say("No volverá a salir en Inicio ni en los mix")
                close()
            }
            Option(Icons.Filled.VisibilityOff, "Ocultar recomendaciones de este artista", song.artistName().isNotEmpty()) {
                Store.hideArtist(song.artistName())
                say("Ocultaste a ${song.artistName()} en Inicio y en los mix")
                close()
            }
        }
    }
}

@Composable
private fun RowScope.Tile(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().height(72.dp)) {
            Icon(icon, null)
        }
        Text(label, Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun Option(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f)
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color)
        Text(label, Modifier.padding(start = 24.dp), color = color)
    }
}
