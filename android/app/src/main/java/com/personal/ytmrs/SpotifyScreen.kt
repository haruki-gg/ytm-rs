package com.personal.ytmrs

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Imports Spotify playlists and favourite songs: from a public link, or from files. */
@Composable
fun SpotifyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var sources by remember { mutableStateOf(emptyList<Source>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val progress = SpotifyImport.progress
    val signedIn = Account.signedIn()

    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        error = null
        scope.launch {
            try {
                sources = withContext(Dispatchers.IO) {
                    uris.flatMap { uri ->
                        val name = context.contentResolver.query(uri, null, null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                        } ?: "playlist"
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                        SpotifyImport.fromFile(name, text)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "No pude leer el archivo"
            }
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Volver") }
                Text("Importar de Spotify", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        if (!signedIn) {
            item {
                Text(
                    "Primero inicia sesión con Google en Biblioteca: las canciones se guardan en tu cuenta de YouTube Music.",
                    Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        progress?.let { p ->
            item {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(p.stage, Modifier.padding(top = 4.dp))
                        if (!p.finished) {
                            LinearProgressIndicator(progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                        Text("${p.done} de ${p.total} buscadas • ${p.found} encontradas", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                        if (p.finished && p.missing.isNotEmpty()) {
                            Text("Sin coincidencia (${p.missing.size}):", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                            p.missing.take(30).forEach { Text("• ${it.title}${if (it.artist.isEmpty()) "" else " — ${it.artist}"}", style = MaterialTheme.typography.bodySmall) }
                            if (p.missing.size > 30) Text("…y ${p.missing.size - 30} más", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(Modifier.padding(top = 8.dp)) {
                            if (p.finished) TextButton(onClick = { SpotifyImport.dismiss() }) { Text("Cerrar") }
                            else TextButton(onClick = { SpotifyImport.cancel() }) { Text("Cancelar") }
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Enlace de una playlist pública", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Spotify solo muestra unas 50 canciones por enlace. Para listas largas o privadas usa un archivo.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("https://open.spotify.com/playlist/…") },
                )
                Button(
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                sources = listOf(withContext(Dispatchers.IO) { SpotifyImport.fromLink(link) })
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: "No pude leer el enlace"
                            }
                            busy = false
                        }
                    },
                    enabled = link.isNotBlank() && !busy,
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Buscar") }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Archivos con todas tus listas y favoritas", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pide tu información en spotify.com/account/privacy (Datos de la cuenta) y elige YourLibrary.json y los Playlist.json, o exporta con Exportify y elige los CSV. Puedes elegir varios archivos a la vez.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { files.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Elegir archivos") }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
        error?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
        if (sources.isNotEmpty()) {
            item { Text("Listas encontradas", Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium) }
            items(sources) { source ->
                ListItem(
                    headlineContent = { Text(source.name) },
                    supportingContent = {
                        Column {
                            Text(if (source.tracks.size == 1) "1 canción" else "${source.tracks.size} canciones")
                            Row {
                                TextButton(
                                    onClick = { SpotifyImport.start(context, source, asLiked = false) },
                                    enabled = signedIn && !SpotifyImport.running,
                                ) { Text("Crear playlist") }
                                if (source.favorites) {
                                    TextButton(
                                        onClick = { SpotifyImport.start(context, source, asLiked = true) },
                                        enabled = signedIn && !SpotifyImport.running,
                                    ) { Text("Dar me gusta") }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}
