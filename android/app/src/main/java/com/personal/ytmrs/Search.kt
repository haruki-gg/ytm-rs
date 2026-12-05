package com.personal.ytmrs

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Kept while another tab is shown. */
class SearchState {
    var query by mutableStateOf("")
    /** The search was sent: show its results without suggestions. */
    var sent by mutableStateOf(false)
    var results by mutableStateOf<Results?>(null)
    /** The words [results] are for. */
    var found by mutableStateOf("")
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
    /** 0 everything, 1 albums, 2 playlists, 3 artists. */
    var kind by mutableIntStateOf(0)
    /** Albums or playlists, and the kind and words they are for. */
    var lists by mutableStateOf<List<Song>?>(null)
    var listsFor = ""
    var listsError by mutableStateOf<String?>(null)
    val artist = ArtistState()
    val list = OpenList()
    val scroll = LazyListState()

    fun type(text: String) {
        query = text
        sent = false
    }

    fun openArtist(id: String) = artist.open(id)
}

private val KINDS = listOf("Todo", "Álbumes", "Playlists", "Artistas")

/** The latest searches, kept on this phone. */
private object Recent {
    private fun prefs(context: Context) = context.getSharedPreferences("search", Context.MODE_PRIVATE)

    fun read(context: Context): List<String> = runCatching {
        val a = JSONArray(prefs(context).getString("recent", "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    fun write(context: Context, words: List<String>) {
        prefs(context).edit().putString("recent", JSONArray(words).toString()).apply()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(state: SearchState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit, onRadio: (List<Song>, Int) -> Unit) {
    if (state.artist.id != null) {
        ArtistScreen(state.artist, canPlay, onPlay, onEnqueue, onRadio)
        return
    }
    if (state.list.list != null) {
        ListScreen(state.list, canPlay, onPlay, onEnqueue)
        return
    }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var recent by remember { mutableStateOf(Recent.read(context)) }
    val words = state.query.trim()

    fun keep(text: String) {
        if (text.isBlank()) return
        recent = (listOf(text) + recent.filterNot { it.equals(text, ignoreCase = true) }).take(20)
        Recent.write(context, recent)
    }

    fun forget(text: String) {
        recent = recent - text
        Recent.write(context, recent)
    }

    fun send(text: String) {
        state.query = text
        state.sent = true
        keep(text.trim())
        focus.clearFocus()
    }

    // Each letter restarts this: only a pause in typing asks YouTube.
    LaunchedEffect(words, state.attempt) {
        state.error = null
        if (words.isEmpty()) {
            state.results = null
            state.found = ""
            state.loading = false
            return@LaunchedEffect
        }
        if (words == state.found && state.results != null) {
            state.loading = false
            return@LaunchedEffect
        }
        state.loading = true
        delay(350)
        try {
            val results = withContext(Dispatchers.IO) { Core.live(words) }
            state.results = results
            state.found = words
            state.scroll.scrollToItem(0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
        state.loading = false
    }
    // Albums and playlists are only asked for when their filter is chosen.
    LaunchedEffect(words, state.kind, state.attempt) {
        state.listsError = null
        val kind = state.kind
        if (words.isEmpty() || (kind != 1 && kind != 2)) return@LaunchedEffect
        val wanted = "$kind:$words"
        if (state.listsFor == wanted && state.lists != null) return@LaunchedEffect
        state.lists = null
        state.listsFor = ""
        delay(350)
        try {
            val found = withContext(Dispatchers.IO) { Core.find(words, kind == 1) }
            state.lists = found
            state.listsFor = wanted
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.listsError = e.message
        }
    }
    if (words.isNotEmpty()) BackHandler { state.type("") }

    Column(Modifier.fillMaxSize()) {
        TextField(
            value = state.query,
            onValueChange = { state.type(it) },
            placeholder = { Text("Escribe lo que quieres buscar") },
            singleLine = true,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
            leadingIcon = {
                if (words.isEmpty()) {
                    Icon(Icons.Filled.Search, null)
                } else {
                    IconButton(onClick = { state.type("") }) { Icon(Icons.Filled.ArrowBack, "Volver") }
                }
            },
            trailingIcon = {
                if (state.query.isNotEmpty()) IconButton(onClick = { state.type("") }) { Icon(Icons.Filled.Close, "Borrar") }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { send(state.query) }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
        val filtered = words.isNotEmpty() && (state.kind == 1 || state.kind == 2)
        if (words.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(KINDS.size) { i ->
                    FilterChip(
                        selected = state.kind == i,
                        onClick = {
                            state.kind = i
                            focus.clearFocus()
                            keep(words)
                        },
                        label = { Text(KINDS[i]) },
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            val waiting = if (filtered) state.listsFor != "${state.kind}:$words" && state.listsError == null else state.loading
            if (waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        val failure = if (filtered) state.listsError else state.error
        failure?.let {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Error: $it", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, maxLines = 3)
                TextButton(onClick = { state.attempt++ }) { Text("Reintentar") }
            }
        }
        val results = if (words.isEmpty()) null else state.results
        val past = if (words.isEmpty()) recent else recent.filter { it.startsWith(words, ignoreCase = true) }.take(2)
        val suggestions = results?.suggestions.orEmpty().filterNot { s -> past.any { it.equals(s, ignoreCase = true) } }
        if (filtered) {
            val found = state.lists?.takeIf { state.listsFor == "${state.kind}:$words" }
            LazyColumn(Modifier.weight(1f)) {
                items(found.orEmpty()) { row ->
                    PageRow(row) {
                        keep(words)
                        focus.clearFocus()
                        state.list.open(row)
                    }
                }
                if (found?.isEmpty() == true) item { Text("Sin resultados", Modifier.padding(16.dp)) }
            }
        } else if (words.isNotEmpty() && state.kind == 3) {
            val found = results?.takeIf { state.found == words }
            LazyColumn(Modifier.weight(1f)) {
                items(found?.artists.orEmpty()) { artist ->
                    PageRow(artist, round = true) {
                        keep(words)
                        focus.clearFocus()
                        state.openArtist(artist.id)
                    }
                }
                if (found?.artists?.isEmpty() == true) item { Text("Sin resultados", Modifier.padding(16.dp)) }
            }
        } else LazyColumn(Modifier.weight(1f), state = state.scroll) {
            if (!state.sent) {
                items(past) { text -> WordRow(text, words, Icons.Filled.History, { send(text) }, { state.type(text) }, { forget(text) }) }
                items(suggestions.take(2)) { text -> WordRow(text, words, Icons.Filled.Search, { send(text) }, { state.type(text) }) }
            }
            if (results != null) {
                items(results.artists.take(1)) { artist ->
                    ListItem(
                        leadingContent = { AsyncImage(artist.thumbnail, null, Modifier.size(56.dp).clip(CircleShape), contentScale = ContentScale.Crop) },
                        headlineContent = { Text(artist.title, fontWeight = FontWeight.SemiBold) },
                        supportingContent = { Text(artist.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Icon(Icons.Filled.ChevronRight, "Ver perfil") },
                        modifier = Modifier.clickable {
                            keep(words)
                            focus.clearFocus()
                            state.openArtist(artist.id)
                        },
                    )
                }
                val songs = results.songs
                val first = if (state.sent) songs.size else 4
                itemsIndexed(songs.take(first)) { i, song ->
                    ResultRow(song, canPlay) { keep(state.found); focus.clearFocus(); onRadio(songs, i) }
                }
                if (!state.sent) {
                    items(suggestions.drop(2)) { text -> WordRow(text, words, Icons.Filled.Search, { send(text) }, { state.type(text) }) }
                    if (songs.size > first) {
                        item { TextButton(onClick = { send(state.query) }, modifier = Modifier.padding(8.dp)) { Text("Ver todos los resultados") } }
                    }
                }
                if (songs.isEmpty() && results.artists.isEmpty()) item { Text("Sin resultados", Modifier.padding(16.dp)) }
            }
        }
    }
}

/** A past search or a suggestion, with what was already typed in bold. */
@Composable
private fun WordRow(text: String, typed: String, icon: ImageVector, onSend: () -> Unit, onFill: () -> Unit, onForget: (() -> Unit)? = null) {
    val label = buildAnnotatedString {
        val bold = if (typed.isNotEmpty() && text.startsWith(typed, ignoreCase = true)) typed.length else 0
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.take(bold)) }
        append(text.drop(bold))
    }
    ListItem(
        leadingContent = { Icon(icon, null) },
        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Row {
                if (onForget != null) IconButton(onClick = onForget) { Icon(Icons.Filled.Close, "Quitar del historial") }
                IconButton(onClick = onFill) { Icon(Icons.Filled.NorthWest, "Completar") }
            }
        },
        modifier = Modifier.clickable(onClick = onSend),
    )
}

@Composable
internal fun ResultRow(song: Song, enabled: Boolean, onClick: () -> Unit) = SwipeToQueue(song) {
    ListItem(
        leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
        headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = { MoreButton(song) },
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

/** A row that opens a page: an album, a playlist, or with [round], an artist. */
@Composable
internal fun PageRow(row: Song, round: Boolean = false, onClick: () -> Unit) {
    ListItem(
        leadingContent = { AsyncImage(row.thumbnail, null, Modifier.size(56.dp).clip(if (round) CircleShape else RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
        headlineContent = { Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(row.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = { Icon(Icons.Filled.ChevronRight, "Abrir") },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
