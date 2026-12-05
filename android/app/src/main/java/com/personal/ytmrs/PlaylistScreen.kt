package com.personal.ytmrs

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LIKED_TINT = Color(0xFF6B3FD1)

/** The cover's average colour, darkened: it tints the top of the page. */
@Composable
internal fun rememberTint(url: String, fallback: Color): Color {
    val context = LocalContext.current
    var tint by remember(url) { mutableStateOf(fallback) }
    LaunchedEffect(url) {
        if (url.isEmpty()) return@LaunchedEffect
        runCatching {
            val request = ImageRequest.Builder(context).data(url).allowHardware(false).size(64).build()
            val bitmap = (context.imageLoader.execute(request) as? SuccessResult)?.drawable?.toBitmap() ?: return@runCatching
            val pixel = Bitmap.createScaledBitmap(bitmap, 1, 1, true).getPixel(0, 0)
            tint = lerp(Color(pixel), Color.Black, 0.3f)
        }
    }
    return tint
}

@Composable
private fun RoundButton(size: Dp, color: Color, enabled: Boolean = true, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(color).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** What the account can do with the list: [saved] is null when it cannot be saved. */
class ListManage(
    val saved: Boolean?,
    val onSave: () -> Unit,
    val owned: Boolean,
    val onRename: () -> Unit,
    val onPrivacy: () -> Unit,
    val onDelete: () -> Unit,
    /** Moves the song at one place of the list to another. */
    val onMove: (Int, Int) -> Unit,
    val onAdd: () -> Unit,
    val onRemoveMany: (List<Song>) -> Unit,
)

/**
 * A playlist's or album's page: cover and count over a tinted top, play and shuffle,
 * the list's own options behind the three dots, and its songs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPage(
    list: Song,
    songs: List<Song>?,
    error: String?,
    canPlay: Boolean,
    onPlay: (List<Song>, Int) -> Unit,
    onEnqueue: (List<Song>, Boolean) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRemoved: (Song) -> Unit,
    /** Opened from the downloads: nothing to refresh, and no playlist to edit. */
    offline: Boolean = false,
    manage: ListManage? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sorted by remember(list.id) { mutableStateOf(false) }
    var searching by remember(list.id) { mutableStateOf(false) }
    var query by remember(list.id) { mutableStateOf("") }
    var menu by remember(list.id) { mutableStateOf(false) }
    var reordering by remember(list.id) { mutableStateOf(false) }
    val drag = remember(list.id) { DragState() }
    var selecting by remember(list.id) { mutableStateOf(false) }

    val all = songs.orEmpty()
    val ordered = if (sorted) all.sortedBy { it.title.lowercase() } else all
    val needle = query.trim()
    val shown = if (searching && needle.isNotEmpty()) {
        ordered.filter { it.title.contains(needle, ignoreCase = true) || it.subtitle.contains(needle, ignoreCase = true) }
    } else {
        ordered
    }
    val ref = remember(list.id, onRemoved, offline) { if (offline) null else PlaylistRef(list.id, onRemoved) }
    val liked = list.id == "LM"
    val saved = Store.savedLists.firstOrNull { it.list.id == list.id }
    val job = Downloads.lists[list.id]
    val status = when {
        job != null -> " • Descargando ${job.done}/${job.total}"
        saved != null && !offline -> " • Descargada"
        else -> ""
    }
    val base = songs?.let { if (it.size == 1) "1 canción" else "${it.size} canciones" }.orEmpty()
    val count = if (base.isEmpty()) base else base + status
    val tint = rememberTint(list.thumbnail, if (liked) LIKED_TINT else MaterialTheme.colorScheme.surfaceVariant)
    val background = MaterialTheme.colorScheme.background
    val ready = canPlay && shown.isNotEmpty()
    // The places chosen in what is shown; they start over when that changes.
    var picked by remember(shown, selecting) { mutableStateOf(emptySet<Int>()) }

    fun say(text: String) = Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()

    /** A mix from a song of the list, or the list shuffled when YouTube has none. */
    fun startMix() {
        val seed = all.randomOrNull() ?: return
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { Core.songInfo(seed.id) }
                onPlay(listOf(seed) + info.mix.filter { Store.recommended(it) }, 0)
                Autoplay.on = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "No se pudo comenzar el mix")
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tint, background)))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
                    Spacer(Modifier.weight(1f))
                    if (manage != null && manage.saved != null) {
                        IconButton(onClick = manage.onSave) {
                            Icon(if (manage.saved) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, if (manage.saved) "Quitar de la biblioteca" else "Guardar en la biblioteca")
                        }
                    }
                    IconButton(onClick = { onEnqueue(shown, true) }, enabled = ready) { Icon(Icons.Filled.FastForward, "Reproducir a continuación") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Opciones") }
                }
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (list.thumbnail.isEmpty()) {
                        Box(
                            Modifier.size(96.dp).clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (liked) Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFFEC4899)))
                                    else Brush.linearGradient(listOf(Color(0xFF3A4A52), Color(0xFF1E282D))),
                                ),
                            contentAlignment = Alignment.Center,
                        ) { Icon(if (liked) Icons.Filled.ThumbUp else Icons.Filled.MusicNote, null, Modifier.size(52.dp), tint = Color.White) }
                    } else {
                        AsyncImage(list.thumbnail, null, Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Crop)
                    }
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(
                            if (liked) "Música que te gustó" else list.title,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (count.isNotEmpty()) Text(count, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (liked) {
                    Text(
                        "Aquí aparecerá la música que marques con “Me gusta” en cualquier app de YouTube.",
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!offline) RoundButton(56.dp, Color.White.copy(alpha = 0.14f), onClick = onRefresh) { Icon(Icons.Filled.Sync, "Actualizar") }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onPlay(shown.shuffled(), 0) }, enabled = ready, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Shuffle, "Aleatorio", Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    RoundButton(72.dp, Color(0xFFF1F1F1).copy(alpha = if (ready) 1f else 0.4f), enabled = ready, onClick = { onPlay(shown, 0) }) {
                        Icon(Icons.Filled.PlayArrow, "Reproducir", Modifier.size(40.dp), tint = Color.Black)
                    }
                }
            }
        }
        if (searching) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    singleLine = true,
                    placeholder = { Text("Buscar en la playlist") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = { IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Filled.Close, "Cerrar búsqueda") } },
                )
            }
        }
        error?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
        if (songs == null && error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (songs?.isEmpty() == true) item { Text("No hay canciones", Modifier.padding(16.dp)) }
        if (songs != null && songs.isNotEmpty() && shown.isEmpty()) item { Text("Sin resultados", Modifier.padding(16.dp)) }
        if (reordering && manage != null && manage.owned) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Arrastra para ordenar", Modifier.weight(1f))
                    TextButton(onClick = { reordering = false }) { Text("Listo") }
                }
            }
            // The list's own order, whatever the screen was sorted or filtered by.
            itemsIndexed(all) { i, song ->
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingContent = { DragHandle(drag, i, all.size, manage.onMove) },
                    colors = ListItemDefaults.colors(containerColor = if (drag.from == i) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent),
                    modifier = Modifier.draggedRow(drag, i, all.size),
                )
            }
        } else if (selecting) {
            itemsIndexed(shown) { i, song ->
                val on = i in picked
                ListItem(
                    headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Checkbox(checked = on, onCheckedChange = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { picked = if (on) picked - i else picked + i },
                )
            }
        } else {
            itemsIndexed(shown) { i, song ->
                SongRow(song, enabled = canPlay, from = ref) { onPlay(shown, i) }
            }
        }
    }
    if (selecting) {
        val removable = manage != null && manage.owned
        SelectionBar(
            chosen = shown.filterIndexed { i, _ -> i in picked },
            onEnqueue = onEnqueue,
            onRemove = if (removable) ({ songs -> manage?.onRemoveMany?.invoke(songs) }) else null,
            onDone = { selecting = false },
        )
    }
    }

    if (menu) {
        ModalBottomSheet(onDismissRequest = { menu = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (liked) "Música que te gustó" else list.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    if (count.isNotEmpty()) Text(count, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { menu = false }) { Icon(Icons.Filled.Close, "Cerrar") }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                val any = all.isNotEmpty()
                if (manage != null) {
                    manage.saved?.let { kept ->
                        Option(if (kept) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, if (kept) "Quitar de la biblioteca" else "Guardar en la biblioteca") {
                            menu = false
                            manage.onSave()
                        }
                    }
                    if (manage.owned) {
                        Option(Icons.Filled.Add, "Agregar canciones") {
                            menu = false
                            manage.onAdd()
                        }
                        Option(Icons.Filled.DragHandle, "Reordenar canciones", all.size > 1) {
                            menu = false
                            searching = false
                            sorted = false
                            reordering = true
                        }
                        Option(Icons.Filled.Edit, "Cambiar nombre") {
                            menu = false
                            manage.onRename()
                        }
                        Option(Icons.Filled.Lock, "Privacidad") {
                            menu = false
                            manage.onPrivacy()
                        }
                        Option(Icons.Filled.DeleteForever, "Eliminar playlist") {
                            menu = false
                            manage.onDelete()
                        }
                    }
                }
                Option(Icons.Filled.Checklist, "Seleccionar canciones", any) {
                    menu = false
                    reordering = false
                    selecting = true
                }
                Option(Icons.Filled.Sort, if (sorted) "Orden original" else "Ordenar por título", any) {
                    sorted = !sorted
                    menu = false
                }
                Option(Icons.Filled.Search, if (searching) "Cerrar búsqueda" else "Buscar en la playlist", any) {
                    searching = !searching
                    query = ""
                    menu = false
                }
                Option(Icons.Filled.Radio, "Comenzar mix", canPlay && any) {
                    menu = false
                    startMix()
                }
                Option(Icons.Filled.PlaylistPlay, "Reproducir a continuación", ready) {
                    onEnqueue(shown, true)
                    menu = false
                }
                Option(Icons.Filled.AddToQueue, "Agregar a la fila", ready) {
                    onEnqueue(shown, false)
                    menu = false
                }
                if (list.id != SINGLES) {
                    when {
                        job != null -> Option(Icons.Filled.Close, "Cancelar descarga (${job.done}/${job.total})") {
                            Downloads.cancelList(list.id)
                            menu = false
                        }
                        saved != null -> {
                            if (!offline) {
                                Option(Icons.Filled.Download, "Actualizar descarga", any) {
                                    Downloads.startList(context, list, all)
                                    menu = false
                                }
                            }
                            Option(Icons.Filled.Delete, "Eliminar descarga") {
                                Downloads.removeList(list.id)
                                menu = false
                                if (offline) onBack()
                            }
                        }
                        else -> Option(Icons.Filled.Download, "Descargar", any && !offline) {
                            Downloads.startList(context, list, all)
                            menu = false
                        }
                    }
                    Option(Icons.Filled.PushPin, if (Store.pinned(list.id)) "Quitar de Accesos directos" else "Fijar en Accesos directos") {
                        Store.togglePin(list)
                        menu = false
                    }
                }
            }
        }
    }
}
