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
    var artist by mutableStateOf<String?>(null)
    var page by mutableStateOf<Artist?>(null)
    val scroll = LazyListState()

    fun type(text: String) {
        query = text
        sent = false
    }

    fun openArtist(id: String) {
        page = null
        error = null
        artist = id
    }
}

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
fun SearchScreen(state: SearchState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onNext: (Song) -> Unit, onQueue: (Song) -> Unit) {
    if (state.artist != null) {
        ArtistScreen(state, canPlay, onPlay, onNext, onQueue)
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
    if (words.isNotEmpty()) BackHandler { state.type("") }

    Column(Modifier.fillMaxSize()) {
        TextField(
            value = state.query,
            onValueChange = { state.type(it) },
            placeholder = { Text("Canciones o artistas") },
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
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.error?.let {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Error: $it", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, maxLines = 3)
                TextButton(onClick = { state.attempt++ }) { Text("Reintentar") }
            }
        }
        val results = if (words.isEmpty()) null else state.results
        val past = if (words.isEmpty()) recent else recent.filter { it.startsWith(words, ignoreCase = true) }.take(2)
        val suggestions = results?.suggestions.orEmpty().filterNot { s -> past.any { it.equals(s, ignoreCase = true) } }
        LazyColumn(Modifier.weight(1f), state = state.scroll) {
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
                    ResultRow(song, canPlay, { keep(state.found); focus.clearFocus(); onPlay(songs, i) }, { onNext(song) }, { onQueue(song) })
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
private fun ResultRow(song: Song, enabled: Boolean, onClick: () -> Unit, onNext: () -> Unit, onQueue: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
        headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }, enabled = enabled) { Icon(Icons.Filled.MoreVert, "Opciones") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Reproducir a continuación") }, onClick = { menu = false; onNext() })
                    DropdownMenuItem(text = { Text("Agregar a la cola") }, onClick = { menu = false; onQueue() })
                }
            }
        },
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
private fun ArtistScreen(state: SearchState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onNext: (Song) -> Unit, onQueue: (Song) -> Unit) {
    val id = state.artist ?: return
    // An album or playlist opened from the profile.
    var open by remember(id) { mutableStateOf<Song?>(null) }
    var songs by remember(open?.id) { mutableStateOf<List<Song>?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    fun back() {
        state.error = null
        if (open != null) open = null else state.artist = null
    }
    BackHandler { back() }
    LaunchedEffect(id, open?.id, attempt) {
        val list = open
        if (if (list == null) state.page != null else songs != null) return@LaunchedEffect
        state.error = null
        try {
            if (list == null) {
                state.page = withContext(Dispatchers.IO) { Core.artist(id) }
            } else {
                songs = withContext(Dispatchers.IO) { Core.account(list.id) }
                    .map { if (it.thumbnail.isEmpty()) it.copy(thumbnail = list.thumbnail) else it }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    val page = state.page
    val list = open
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { back() }) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text(list?.title ?: page?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        }
        state.error?.let {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { attempt++ }) { Text("Reintentar") }
        }
        if ((if (list == null) page == null else songs == null) && state.error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
            if (list != null) {
                val rows = songs.orEmpty()
                itemsIndexed(rows) { i, song -> ResultRow(song, canPlay, { onPlay(rows, i) }, { onNext(song) }, { onQueue(song) }) }
            } else if (page != null) {
                item {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(page.thumbnail, null, Modifier.size(180.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        Text(page.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        if (page.listeners.isNotEmpty()) Text(page.listeners, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { onPlay(page.songs, 0) }, enabled = canPlay && page.songs.isNotEmpty()) { Text("Reproducir") }
                            page.allSongs?.let { all ->
                                OutlinedButton(onClick = { open = Song(all, "Canciones de ${page.name}", "", page.thumbnail) }) { Text("Todas las canciones") }
                            }
                        }
                    }
                }
                if (page.songs.isNotEmpty()) item { Heading("Populares") }
                itemsIndexed(page.songs) { i, song -> ResultRow(song, canPlay, { onPlay(page.songs, i) }, { onNext(song) }, { onQueue(song) }) }
                items(page.sections) { section ->
                    Heading(section.title)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(section.items) { item ->
                            Cover(item.song) {
                                if (item.isList) open = item.song else if (canPlay) onPlay(listOf(item.song), 0)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}
