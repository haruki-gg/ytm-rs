package com.personal.ytmrs

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search and suggestions to add songs to an own playlist. [onClose] is told whether any were added. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSongsSheet(listId: String, present: List<Song>, onClose: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<Song>()) }
    var suggested by remember { mutableStateOf(emptyList<Song>()) }
    var added by remember { mutableStateOf(emptySet<String>()) }
    var adding by remember { mutableStateOf(emptySet<String>()) }
    val have = remember { present.map { it.id }.toSet() }

    LaunchedEffect(listId) {
        val seed = present.randomOrNull() ?: Store.recent.randomOrNull() ?: return@LaunchedEffect
        try {
            suggested = withContext(Dispatchers.IO) { Core.songInfo(seed.id) }.mix.filter { it.id !in have && Store.recommended(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Searching still works without suggestions.
        }
    }
    LaunchedEffect(query) {
        if (query.isBlank()) {
            found = emptyList()
            return@LaunchedEffect
        }
        delay(400)
        try {
            found = withContext(Dispatchers.IO) { Core.songs(query.trim()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(app, e.message ?: "No se pudo buscar", Toast.LENGTH_SHORT).show()
        }
    }

    fun add(song: Song) {
        if (song.id in added || song.id in adding) return
        adding = adding + song.id
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Core.change("add", song.id, listId) }
                added = added + song.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(app, e.message ?: "No se pudo agregar", Toast.LENGTH_LONG).show()
            }
            adding = adding - song.id
        }
    }

    ModalBottomSheet(onDismissRequest = { onClose(added.isNotEmpty()) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            placeholder = { Text("Buscar canciones para agregar") },
        )
        Text(if (query.isBlank()) "Sugerencias" else "Resultados", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
            items(if (query.isBlank()) suggested else found) { song ->
                val done = song.id in added || song.id in have
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
                    trailingContent = {
                        IconButton(onClick = { add(song) }, enabled = !done && song.id !in adding) {
                            Icon(if (done) Icons.Filled.Check else Icons.Filled.Add, if (done) "Ya está" else "Agregar")
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}

/**
 * What can be done with several songs at once. [onRemove] is null where songs cannot be taken
 * out; [onDone] ends the selection.
 */
@Composable
fun SelectionBar(chosen: List<Song>, onEnqueue: (List<Song>, Boolean) -> Unit, onRemove: ((List<Song>) -> Unit)?, onDone: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    var picking by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val any = chosen.isNotEmpty()

    Surface(tonalElevation = 6.dp) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (chosen.size == 1) "1 seleccionada" else "${chosen.size} seleccionadas", Modifier.weight(1f))
                TextButton(onClick = onDone) { Text("Cancelar") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                TextButton(onClick = { onEnqueue(chosen, true); onDone() }, enabled = any) { Text("A continuación") }
                TextButton(onClick = { onEnqueue(chosen, false); onDone() }, enabled = any) { Text("A la fila") }
                TextButton(onClick = {
                    chosen.forEach { Downloads.start(context, it, quiet = true) }
                    Toast.makeText(app, "Descargas agregadas", Toast.LENGTH_SHORT).show()
                    onDone()
                }, enabled = any) { Text("Descargar") }
                if (Account.signedIn()) TextButton(onClick = { picking = true }, enabled = any) { Text("A una playlist") }
                if (onRemove != null) TextButton(onClick = { confirm = true }, enabled = any) { Text("Quitar") }
            }
        }
    }

    if (picking) {
        PickPlaylist(chosen, onDismiss = { picking = false }) {
            picking = false
            onDone()
        }
    }
    if (confirm && onRemove != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("¿Quitar de la playlist?") },
            text = { Text("Se quitarán ${chosen.size} canciones.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onRemove(chosen)
                    onDone()
                }) { Text("Quitar") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun PickPlaylist(songs: List<Song>, onDismiss: () -> Unit, onAdded: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var lists by remember { mutableStateOf<List<Song>?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()

    LaunchedEffect(Unit) {
        try {
            lists = withContext(Dispatchers.IO) { Core.ownPlaylists() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say(e.message ?: "No se pudieron leer tus playlists")
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Agregar a una playlist") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (lists == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                lists.orEmpty().forEach { list ->
                    Text(
                        list.title,
                        Modifier.fillMaxWidth().clickable(enabled = !busy) {
                            busy = true
                            scope.launch {
                                var done = 0
                                try {
                                    withContext(Dispatchers.IO) {
                                        songs.forEach {
                                            Core.change("add", it.id, list.id)
                                            done++
                                        }
                                    }
                                    say("Agregadas $done a ${list.title}")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    say("Se agregaron $done de ${songs.size}: ${e.message}")
                                }
                                LibraryEvents.bump()
                                onAdded()
                            }
                        }.padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancelar") } },
    )
}
