package com.personal.ytmrs

import android.content.Intent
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

/** Imports Spotify playlists and favourite songs: signing in to Spotify, from a public link, or from files. */
@Composable
fun SpotifyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var sources by remember { mutableStateOf(emptyList<Source>()) }
    var lists by remember { mutableStateOf<List<SpotifyEntry>?>(null) }
    var savedCount by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val progress = SpotifyImport.progress
    val signedIn = Account.signedIn()
    val connected = SpotifyAuth.connected

    // Spotify's own sign-in page: when it closes signed in, `connected` turns on and the account is read.
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { error = null }

    // Signed in: read what the account has.
    LaunchedEffect(connected) {
        if (!connected) {
            lists = null
            savedCount = null
            return@LaunchedEffect
        }
        try {
            withContext(Dispatchers.IO) {
                val account = SpotifyAuth.account()
                // -1 when Spotify does not say how many.
                savedCount = account.library.firstOrNull { it.liked }?.count ?: -1
                lists = account.library.filter { !it.liked }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "No pude leer tu cuenta de Spotify"
        }
    }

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

    fun favorites(asLiked: Boolean) = ImportEntry("Canciones favoritas de Spotify", maxOf(0, savedCount ?: 0), asLiked) { SpotifyAuth.liked().tracks }
    fun playlist(l: SpotifyEntry) = ImportEntry(l.name, maxOf(0, l.count), false) { SpotifyAuth.playlist(l.id).tracks }
    val canImport = signedIn && !SpotifyImport.running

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
                        p.results.forEach { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall) }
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

        // ---- Signing in to Spotify
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Tu cuenta de Spotify", style = MaterialTheme.typography.titleMedium)
                if (!connected) {
                    Text(
                        "Inicia sesión con tu cuenta de Spotify (gratis o Premium) para traer tus canciones favoritas y tus playlists.",
                        Modifier.padding(top = 4.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { login.launch(Intent(context, SpotifyLoginActivity::class.java)) },
                        enabled = !busy,
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Iniciar sesión en Spotify") }
                } else {
                    Text("Conectado como ${SpotifyAuth.userName ?: "tu cuenta"}", Modifier.padding(top = 4.dp))
                    Row(Modifier.padding(top = 8.dp)) {
                        Button(
                            onClick = {
                                val all = mutableListOf<ImportEntry>()
                                if (savedCount != 0) all += favorites(asLiked = true)
                                lists.orEmpty().filter { it.count != 0 }.forEach { all += playlist(it) }
                                SpotifyImport.startMany(all)
                            },
                            enabled = canImport && lists != null,
                        ) { Text("Importar todo") }
                        TextButton(onClick = { SpotifyAuth.logout() }) { Text("Cerrar sesión") }
                    }
                    Text(
                        "“Importar todo” da me gusta a tus favoritas y crea una playlist por cada lista tuya.",
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (connected) {
            if (lists == null && error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
            savedCount?.let { n ->
                item {
                    ListItem(
                        headlineContent = { Text("Canciones favoritas") },
                        supportingContent = {
                            Column {
                                Text(if (n < 0) "Tus canciones favoritas" else if (n == 1) "1 canción" else "$n canciones")
                                Row {
                                    TextButton(onClick = { SpotifyImport.startMany(listOf(favorites(true))) }, enabled = canImport && n != 0) { Text("Dar me gusta") }
                                    TextButton(onClick = { SpotifyImport.startMany(listOf(favorites(false))) }, enabled = canImport && n != 0) { Text("Crear playlist") }
                                }
                            }
                        },
                    )
                }
            }
            items(lists.orEmpty()) { l ->
                ListItem(
                    headlineContent = { Text(l.name) },
                    supportingContent = {
                        Column {
                            val detail = listOf(
                                if (l.count < 0) null else if (l.count == 1) "1 canción" else "${l.count} canciones",
                                l.owner.ifBlank { null },
                            ).filterNotNull().joinToString(" • ")
                            if (detail.isNotEmpty()) Text(detail)
                            TextButton(onClick = { SpotifyImport.startMany(listOf(playlist(l))) }, enabled = canImport && l.count != 0) { Text("Crear playlist") }
                        }
                    },
                )
            }
        }

        // ---- Other ways
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                HorizontalDivider(Modifier.padding(bottom = 16.dp))
                Text("Enlace de una playlist", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pega el enlace de cualquier playlist pública, sin iniciar sesión.",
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
                Text("Archivos exportados", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Los JSON de tu información de Spotify (spotify.com/account/privacy) o los CSV de Exportify. Puedes elegir varios a la vez.",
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
                                TextButton(onClick = { SpotifyImport.start(source, asLiked = false) }, enabled = canImport) { Text("Crear playlist") }
                                if (source.favorites) {
                                    TextButton(onClick = { SpotifyImport.start(source, asLiked = true) }, enabled = canImport) { Text("Dar me gusta") }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}
