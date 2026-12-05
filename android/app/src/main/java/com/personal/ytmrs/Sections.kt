package com.personal.ytmrs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rows of covers: a song plays (holding it opens its options), a list opens. */
@Composable
private fun Shelves(sections: List<Section>, canPlay: Boolean, onRadio: (List<Song>, Int) -> Unit, onOpen: (Song) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        items(sections) { section ->
            val songs = section.items.filter { !it.isList }.map { it.song }
            Text(
                section.title,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(section.items) { item ->
                    Cover(item.song, if (item.isList) null else ({ SongMenu.open(item.song) })) {
                        if (item.isList) onOpen(item.song) else if (canPlay) onRadio(songs, songs.indexOf(item.song).coerceAtLeast(0))
                    }
                }
            }
        }
    }
}

/** Reads sections with [load] and shows them. */
@Composable
fun LoadedShelves(key: Any, load: () -> List<Section>, canPlay: Boolean, onRadio: (List<Song>, Int) -> Unit, onOpen: (Song) -> Unit) {
    var found by remember(key) { mutableStateOf<List<Section>?>(null) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var attempt by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, attempt) {
        error = null
        try {
            found = withContext(Dispatchers.IO) { load() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message
        }
    }
    val sections = found?.map { s -> s.copy(items = s.items.filter { it.isList || Store.recommended(it.song) }) }?.filter { it.items.isNotEmpty() }
    Column(Modifier.fillMaxSize()) {
        error?.let {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { attempt++ }) { Text("Reintentar") }
        }
        if (sections == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (sections?.isEmpty() == true) Text("No hay nada que mostrar", Modifier.padding(16.dp))
        Shelves(sections.orEmpty(), canPlay, onRadio, onOpen)
    }
}

/** New releases and charts, as YouTube Music's Explore has them. */
@Composable
fun ExploreScreen(canPlay: Boolean, onRadio: (List<Song>, Int) -> Unit, onOpen: (Song) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text("Explorar", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        LoadedShelves("explore", { Core.explore() }, canPlay, onRadio, onOpen)
    }
}
