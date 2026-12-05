package com.personal.ytmrs

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A playlist or album open on some screen, kept while another tab is shown. */
class OpenList {
    var list by mutableStateOf<Song?>(null)
        private set
    var page by mutableStateOf<PageInfo?>(null)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
        private set

    fun open(list: Song) {
        page = null
        error = null
        this.list = list
    }

    fun close() {
        list = null
        page = null
        error = null
    }

    fun reload() {
        page = null
        error = null
        attempt++
    }

    /** A list opened from a link learns its name and cover once read. */
    fun fill(title: String, thumbnail: String) {
        list = list?.let { it.copy(title = it.title.ifEmpty { title }, thumbnail = it.thumbnail.ifEmpty { thumbnail }) }
    }

    fun renamed(title: String) {
        list = list?.copy(title = title)
    }
}

/** Which albums and playlists are in the account's library, read when first needed. */
object SavedLibrary {
    var albums by mutableStateOf<Set<String>?>(null)
    var playlists by mutableStateOf<Set<String>?>(null)

    fun clear() {
        albums = null
        playlists = null
    }
}

private val PRIVACY = listOf("PRIVATE" to "Privada", "UNLISTED" to "Oculta (solo con el enlace)", "PUBLIC" to "Pública")

/** A playlist's or album's page, read from YouTube, with what the account can do with it. */
@Composable
fun ListScreen(state: OpenList, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit) {
    val list = state.list ?: return
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var renaming by remember(list.id) { mutableStateOf(false) }
    var privacy by remember(list.id) { mutableStateOf(false) }
    var deleting by remember(list.id) { mutableStateOf(false) }
    var busy by remember(list.id) { mutableStateOf(false) }
    var adding by remember(list.id) { mutableStateOf(false) }

    fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()

    /** Changes the list in the account; [after] runs once YouTube accepts it. */
    fun change(done: String, kind: String, id: String, target: String = "", after: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Core.change(kind, id, target) }
                after()
                LibraryEvents.bump()
                say(done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "No se pudo")
            }
            busy = false
        }
    }

    /** Shown at once; a move YouTube refuses reads the list again. */
    fun move(from: Int, to: Int) {
        val before = state.page ?: return
        if (busy || from !in before.songs.indices || to !in before.songs.indices) return
        val songs = before.songs.toMutableList()
        val moved = songs.removeAt(from)
        songs.add(to, moved)
        val setId = moved.setId ?: return
        val next = songs.getOrNull(to + 1)
        val successor = if (next == null) "" else next.setId ?: return
        busy = true
        state.page = before.copy(songs = songs)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Core.change("move", list.id, successor, setId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("No se pudo mover. Si la playlist no está en orden manual, YouTube no deja reordenarla.")
                state.reload()
            }
            busy = false
        }
    }

    /** Takes several songs out of an own playlist, then reads it again. */
    fun removeMany(songs: List<Song>) {
        if (busy) return
        busy = true
        scope.launch {
            var done = 0
            try {
                withContext(Dispatchers.IO) {
                    songs.forEach { song ->
                        val setId = song.setId
                        if (setId != null) {
                            Core.change("remove", song.id, list.id, setId)
                            done++
                        }
                    }
                }
                say("Quitadas: $done")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Se quitaron $done de ${songs.size}: ${e.message}")
            }
            busy = false
            state.reload()
        }
    }

    BackHandler { state.close() }
    LaunchedEffect(list.id, state.attempt, state.page == null) {
        if (state.page != null) return@LaunchedEffect
        state.error = null
        try {
            val found = withContext(Dispatchers.IO) { Core.page(list.id) }
            if (list.id == "LM") Store.syncLikes(found.songs)
            if (list.title.isEmpty()) state.fill(found.title.ifEmpty { "Playlist" }, found.thumbnail)
            // An album's rows have no covers of their own: they take the album's.
            state.page = found.copy(songs = found.songs.map { if (it.thumbnail.isEmpty()) it.copy(thumbnail = list.thumbnail) else it })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    val page = state.page
    val album = list.id.startsWith("MPRE")
    // Liked Music, saved episodes and personal mixes are not things to save; your own lists are already there.
    val automatic = list.id == "LM" || list.id == "SE" || (list.id.startsWith("RD") && !list.id.startsWith("RDCLAK"))
    val saveId = if (page == null || page.owned || automatic || !Account.signedIn()) null else page.saveId
    val saved = if (album) SavedLibrary.albums else SavedLibrary.playlists
    LaunchedEffect(saveId, saved == null) {
        if (saveId == null || saved != null) return@LaunchedEffect
        try {
            val ids = withContext(Dispatchers.IO) { if (album) Core.savedAlbums() else Core.account() }.map { it.id }.toSet()
            if (album) SavedLibrary.albums = ids else SavedLibrary.playlists = ids
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without the library the save button is just not shown.
        }
    }
    val kept = if (saveId == null || saved == null) null else list.id in saved

    val manage = if (page == null || automatic) {
        null
    } else {
        ListManage(
            saved = kept,
            onSave = {
                val id = saveId
                if (id != null && kept != null) {
                    change(if (kept) "Quitada de tu biblioteca" else "Guardada en tu biblioteca", if (kept) "unsaveList" else "saveList", id) {
                        val now = saved.orEmpty().let { if (kept) it - list.id else it + list.id }
                        if (album) SavedLibrary.albums = now else SavedLibrary.playlists = now
                    }
                }
            },
            owned = page.owned && Account.signedIn(),
            onRename = { renaming = true },
            onPrivacy = { privacy = true },
            onDelete = { deleting = true },
            onMove = { from, to -> move(from, to) },
            onAdd = { adding = true },
            onRemoveMany = { removeMany(it) },
        )
    }

    if (adding) {
        AddSongsSheet(list.id, page?.songs.orEmpty()) { changed ->
            adding = false
            if (changed) state.reload()
        }
    }

    PlaylistPage(
        list = list,
        songs = if (list.id == "LM") page?.songs?.let { Store.likedView(it) } else page?.songs,
        error = state.error,
        canPlay = canPlay,
        onPlay = onPlay,
        onEnqueue = onEnqueue,
        onBack = { state.close() },
        onRefresh = {
            SavedLibrary.clear()
            state.reload()
        },
        onRemoved = { gone -> state.page = state.page?.let { p -> p.copy(songs = p.songs.filter { it !== gone }) } },
        manage = manage,
    )

    if (renaming) {
        NewPlaylistDialog(onDismiss = { renaming = false }, heading = "Cambiar nombre", initial = list.title, action = "Guardar") { title ->
            renaming = false
            change("Nombre cambiado", "rename", list.id, title) {
                state.renamed(title)
                Store.renamePin(list.id, title)
            }
        }
    }
    if (privacy) {
        AlertDialog(
            onDismissRequest = { privacy = false },
            title = { Text("¿Quién puede verla?") },
            text = {
                androidx.compose.foundation.layout.Column {
                    PRIVACY.forEach { (value, label) ->
                        TextButton(onClick = {
                            privacy = false
                            change("Privacidad: $label", "privacy", list.id, value) {}
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { privacy = false }) { Text("Cancelar") } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("¿Eliminar playlist?") },
            text = { Text("“${list.title}” se borrará de tu cuenta de YouTube Music. No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    change("Playlist eliminada", "delete", list.id) {
                        if (Store.pinned(list.id)) Store.togglePin(list)
                        SavedLibrary.playlists = SavedLibrary.playlists?.minus(list.id)
                        state.close()
                    }
                }) { Text("Eliminar") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancelar") } },
        )
    }
}
