package com.personal.ytmrs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun day(at: Long): String {
    if (at == 0L) return "Antes"
    val date = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (date) {
        today -> "Hoy"
        today.minusDays(1) -> "Ayer"
        else -> date.format(DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es")))
    }
}

/** What was played: on this phone, and as the account's YouTube Music history has it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(canPlay: Boolean, onRadio: (List<Song>, Int) -> Unit, onBack: () -> Unit) {
    var account by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf<List<Song>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    val signedIn = Account.signedIn()

    LaunchedEffect(account, attempt) {
        if (!account || remote != null) return@LaunchedEffect
        error = null
        try {
            remote = withContext(Dispatchers.IO) { Core.accountHistory() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
            Text("Historial", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (account) {
                TextButton(onClick = {
                    remote = null
                    attempt++
                }) { Text("Actualizar") }
            } else if (Store.history.isNotEmpty()) {
                TextButton(onClick = { confirm = true }) { Text("Borrar todo") }
            }
        }
        if (signedIn) {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !account, onClick = { account = false }, label = { Text("En este teléfono") })
                FilterChip(selected = account, onClick = { account = true }, label = { Text("De tu cuenta") })
            }
        }
        if (account) {
            Text(
                if (Settings.reportHistory) "El historial de YouTube Music de tu cuenta, incluido lo que escuchas aquí."
                else "El historial de YouTube Music de tu cuenta. Para enviar ahí lo que escuchas aquí, actívalo en Ajustes.",
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            if (remote == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            val songs = remote.orEmpty()
            if (remote?.isEmpty() == true) Text("No hay canciones", Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(songs) { i, song -> SongRow(song, enabled = canPlay) { onRadio(songs, i) } }
            }
        } else {
            val entries = Store.history
            if (entries.isEmpty()) Text("Aquí aparecerá lo que escuches.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f)) {
                entries.groupBy { day(it.at) }.forEach { (title, group) ->
                    item {
                        Text(title, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    items(group) { entry ->
                        val song = entry.song
                        SwipeToQueue(song) { ListItem(
                            leadingContent = { AsyncImage(song.thumbnail, null, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) },
                            headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(song.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = { Store.forgetPlayed(entry) }) { Icon(Icons.Filled.Close, "Quitar del historial") }
                                    MoreButton(song)
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(enabled = canPlay) { onRadio(listOf(song), 0) },
                        ) }
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("¿Borrar el historial?") },
            text = { Text("Se borrará lo escuchado en este teléfono. El de tu cuenta de YouTube no cambia.") },
            confirmButton = {
                TextButton(onClick = {
                    Store.clearHistory()
                    confirm = false
                }) { Text("Borrar") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
        )
    }
}
