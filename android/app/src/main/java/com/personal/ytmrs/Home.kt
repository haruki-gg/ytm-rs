package com.personal.ytmrs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

private const val PINS = "Accesos directos"

/** Kept while another tab is shown. */
class HomeState {
    var signedIn = Account.signedIn()
    var chip by mutableStateOf<String?>(null)
    var chips by mutableStateOf(emptyList<Chip>())
    var page by mutableStateOf<HomePage?>(null)
    var error by mutableStateOf<String?>(null)
    var attempt by mutableIntStateOf(0)
    var open by mutableStateOf<Song?>(null)
    var songs by mutableStateOf<List<Song>?>(null)
    var listAttempt by mutableIntStateOf(0)
    val scroll = LazyListState()

    fun reload() {
        page = null
        error = null
        attempt++
    }
}

/** The account's playlists as a section; nothing when they can't be read. */
private fun mine(): Section? {
    if (!Account.signedIn()) return null
    val lists = runCatching { Core.account() }.getOrNull().orEmpty()
    return if (lists.isEmpty()) null else Section("Tus playlists", false, lists.map { Item(it, true) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(state: HomeState, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit, onRadio: (List<Song>, Int) -> Unit) {
    // Signing in or out changes what is recommended.
    LaunchedEffect(Unit) {
        if (state.signedIn != Account.signedIn()) {
            state.signedIn = Account.signedIn()
            state.chip = null
            state.chips = emptyList()
            state.open = null
            state.reload()
        }
    }
    LaunchedEffect(state.chip, state.attempt) {
        if (state.page != null) return@LaunchedEffect
        state.error = null
        try {
            val chip = state.chip
            val found = withContext(Dispatchers.IO) {
                coroutineScope {
                    // Without a mood chosen, YouTube's picks get company from other genres and
                    // moods, and everything is shuffled: each load looks different.
                    val extra = if (chip == null) async { Discover.sections() } else null
                    val page = Core.home(chip)
                    val own = if (chip == null) mine() else null
                    val sections = if (chip == null) {
                        (page.sections.map { it.copy(items = it.items.shuffled()) } + extra?.await().orEmpty()).shuffled()
                    } else {
                        page.sections
                    }
                    page.copy(sections = listOfNotNull(own) + sections)
                }
            }
            if (found.chips.isNotEmpty()) state.chips = found.chips
            state.page = found
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }

    val open = state.open
    if (open != null) {
        OpenList(state, open, canPlay, onPlay, onEnqueue)
        return
    }

    val glow = Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), Color.Transparent), endY = 700f)
    LazyColumn(Modifier.fillMaxSize().background(glow), state = state.scroll, contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Para ti", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { state.reload() }) { Text("Actualizar") }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.chips) { chip ->
                    FilterChip(
                        selected = state.chip == chip.params,
                        onClick = {
                            state.chip = if (state.chip == chip.params) null else chip.params
                            state.reload()
                        },
                        label = { Text(chip.title) },
                    )
                }
            }
        }
        state.error?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
        if (state.page == null && state.error == null) {
            item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
        }
        if (state.page?.sections?.isEmpty() == true) {
            item { Text("No hay recomendaciones por ahora", Modifier.padding(16.dp)) }
        }
        val pinned = if (Store.pins.isEmpty()) emptyList() else listOf(Section(PINS, false, Store.pins.map { Item(it, it.isList()) }))
        val shown = (pinned + state.page?.sections.orEmpty().map { s ->
            s.copy(items = s.items.filter { it.isList || Store.recommended(it.song) })
        }).filter { it.items.isNotEmpty() }
        items(shown) { section ->
            val songs = section.items.filter { !it.isList }.map { it.song }
            fun select(item: Item) {
                if (item.isList) {
                    state.songs = null
                    state.error = null
                    state.open = item.song
                } else if (canPlay) {
                    onRadio(songs, songs.indexOf(item.song).coerceAtLeast(0))
                }
            }
            // Songs go in rows, three or four to a column; covers are for albums and playlists
            // (and for the shortcuts).
            val rowsOfSongs = section.title != PINS && songs.isNotEmpty()
            val covers = if (rowsOfSongs) section.items.filter { it.isList } else section.items
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(section.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (rowsOfSongs) {
                    OutlinedButton(onClick = { onPlay(songs, 0); Autoplay.on = true }, enabled = canPlay) { Text("Reproducir todo") }
                }
            }
            if (rowsOfSongs) {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Four songs to a column, the next one peeking in.
                    items(section.items.filter { !it.isList }.chunked(4)) { column ->
                        Column(Modifier.fillParentMaxWidth(0.9f)) {
                            column.forEach { item -> CompactRow(item.song) { select(item) } }
                        }
                    }
                }
            }
            if (covers.isNotEmpty()) {
                LazyRow(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (rowsOfSongs) 12.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(covers) { item ->
                        // Holding a song's cover opens its options.
                        Cover(item.song, if (item.isList) null else ({ SongMenu.song = item.song })) { select(item) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactRow(song: Song, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(song.thumbnail, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        MoreButton(song)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Cover(song: Song, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.width(150.dp).combinedClickable(onClick = onClick, onLongClick = onHold)) {
        AsyncImage(song.thumbnail, null, Modifier.size(150.dp).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Crop)
        Text(song.title, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(song.subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A playlist's or album's songs, opened from the home page. */
@Composable
private fun OpenList(state: HomeState, list: Song, canPlay: Boolean, onPlay: (List<Song>, Int) -> Unit, onEnqueue: (List<Song>, Boolean) -> Unit) {
    fun close() {
        state.open = null
        state.songs = null
        state.error = null
    }
    BackHandler { close() }
    LaunchedEffect(list.id, state.songs == null, state.listAttempt) {
        if (state.songs != null) return@LaunchedEffect
        state.error = null
        try {
            // An album's rows have no covers of their own: they take the album's.
            state.songs = withContext(Dispatchers.IO) { Core.account(list.id) }
                .map { if (it.thumbnail.isEmpty()) it.copy(thumbnail = list.thumbnail) else it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message
        }
    }
    PlaylistPage(
        list = list,
        songs = state.songs,
        error = state.error,
        canPlay = canPlay,
        onPlay = onPlay,
        onEnqueue = onEnqueue,
        onBack = { close() },
        onRefresh = {
            // After a failed load there are no songs to clear: the count asks again.
            state.songs = null
            state.error = null
            state.listAttempt++
        },
        onRemoved = { gone -> state.songs = state.songs?.filter { it !== gone } },
    )
}
