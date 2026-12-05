package com.personal.ytmrs

import android.content.Context
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import java.io.File
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/** A line and when it starts; -1 in lyrics without timing. */
data class Line(val at: Long, val text: String)

sealed interface Lyrics {
    data object Loading : Lyrics
    data class Found(val lines: List<Line>, val synced: Boolean) : Lyrics
    data class Missing(val message: String) : Lyrics
}

private val cache = HashMap<String, Lyrics>()
private val stamp = Regex("""^\[(\d+):(\d+(?:\.\d+)?)](.*)$""")

private fun parseSynced(text: String) = text.lines().mapNotNull { row ->
    val (minutes, seconds, words) = stamp.find(row.trim())?.destructured ?: return@mapNotNull null
    Line(minutes.toLong() * 60_000 + (seconds.toDouble() * 1000).toLong(), words.trim().ifEmpty { "♪" })
}

private fun search(query: Uri.Builder.() -> Unit): JSONArray {
    val url = Uri.parse("https://lrclib.net/api/search").buildUpon().apply(query).build().toString()
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "ytm-rs-android (personal)")
        if (connection.responseCode != 200) throw java.io.IOException("HTTP ${connection.responseCode}")
        return JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
        connection.disconnect()
    }
}

private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)

/** The closest in length, preferring timed lyrics; versions of another length are left out. */
private fun best(results: JSONArray, seconds: Long): Lyrics.Found? {
    val close = (0 until results.length()).map { results.getJSONObject(it) }
        .filter { abs(it.optDouble("duration", 0.0) - seconds) <= 5 }
        .sortedBy { abs(it.optDouble("duration", 0.0) - seconds) }
    for (r in close) {
        val lines = parseSynced(r.text("syncedLyrics"))
        if (lines.isNotEmpty()) return Lyrics.Found(lines, true)
    }
    val plain = close.firstNotNullOfOrNull { it.text("plainLyrics").ifBlank { null } } ?: return null
    return Lyrics.Found(plain.lines().map { Line(-1, it) }, false)
}

private fun fetch(title: String, subtitle: String, seconds: Long): Lyrics {
    // The search row's second line: "Artists • Album • 3:22".
    val artist = subtitle.substringBefore(" • ").trim()
    val first = artist.split(",", " y ", " & ").first().trim()
    val found = best(search { appendQueryParameter("track_name", title).appendQueryParameter("artist_name", artist) }, seconds)
        ?: best(search { appendQueryParameter("q", "$title $first") }, seconds)
    return found ?: Lyrics.Missing("No se encontró la letra")
}

/** Lyrics once read are kept on the phone, to show without a connection. */
private fun stored(context: Context, id: String) = File(File(context.filesDir, "lyrics").apply { mkdirs() }, id)

private fun readStored(context: Context, id: String): Lyrics.Found? = runCatching {
    val o = JSONObject(stored(context, id).readText())
    val a = o.getJSONArray("lines")
    Lyrics.Found(List(a.length()) { Line(a.getJSONObject(it).getLong("at"), a.getJSONObject(it).getString("text")) }, o.getBoolean("synced"))
}.getOrNull()

private fun store(context: Context, id: String, lyrics: Lyrics.Found) {
    runCatching {
        val a = JSONArray(lyrics.lines.map { JSONObject().put("at", it.at).put("text", it.text) })
        stored(context, id).writeText(JSONObject().put("synced", lyrics.synced).put("lines", a).toString())
    }
}

@Composable
fun rememberLyrics(id: String, title: String, subtitle: String, durationMs: Long): Lyrics {
    val context = LocalContext.current.applicationContext
    var lyrics by remember(id) { mutableStateOf(cache[id] ?: Lyrics.Loading) }
    LaunchedEffect(id, durationMs > 0) {
        if (durationMs <= 0 || cache.containsKey(id)) return@LaunchedEffect
        lyrics = try {
            withContext(Dispatchers.IO) {
                readStored(context, id) ?: fetch(title, subtitle, durationMs / 1000).also { if (it is Lyrics.Found) store(context, id, it) }
            }.also { cache[id] = it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Lyrics.Missing("No se pudo cargar la letra: ${e.message}") // Not cached: tried again.
        }
    }
    return lyrics
}

@Composable
fun LyricsView(lyrics: Lyrics, position: Long, modifier: Modifier = Modifier, onSeek: (Long) -> Unit) {
    when (lyrics) {
        is Lyrics.Loading -> CircularProgressIndicator()
        is Lyrics.Missing -> Text(lyrics.message, textAlign = TextAlign.Center)
        is Lyrics.Found -> {
            val current = if (lyrics.synced) lyrics.lines.indexOfLast { it.at <= position } else -1
            val list = rememberLazyListState()
            BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val third = constraints.maxHeight / 3
                LaunchedEffect(lyrics, current) {
                    if (current >= 0 && !list.isScrollInProgress) list.animateScrollToItem(current, -third)
                }
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    itemsIndexed(lyrics.lines) { i, line ->
                        Text(
                            line.text,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                            color = if (!lyrics.synced || i == current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth().clickable(enabled = lyrics.synced) { onSeek(line.at) }.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}
