package com.personal.ytmrs

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

/** A song as Spotify names it. */
data class Track(val title: String, val artist: String)

/** A list read from Spotify: a playlist, or the favourite songs when [favorites]. */
data class Source(val name: String, val tracks: List<Track>, val favorites: Boolean = false)

/** How an import is going. */
data class ImportProgress(
    val name: String,
    val stage: String,
    val total: Int,
    val done: Int,
    val found: Int,
    val missing: List<Track> = emptyList(),
    val finished: Boolean = false,
)

/**
 * Brings Spotify lists into the YouTube Music account: each song is looked up by title and
 * artist, and what is found becomes a new playlist, or likes.
 */
object SpotifyImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    var progress by mutableStateOf<ImportProgress?>(null)
        private set

    val running get() = job?.isActive == true

    // ---------------------------------------------------------------- reading Spotify

    /** A public playlist or album from its link. Spotify's public page lists only its first songs. */
    fun fromLink(text: String): Source {
        val match = Regex("(playlist|album)[/:]([A-Za-z0-9]{10,})").find(text)
            ?: throw IOException("No es un enlace de playlist o álbum de Spotify")
        val (kind, id) = match.destructured
        val c = URL("https://open.spotify.com/embed/$kind/$id").openConnection() as HttpURLConnection
        val html = try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", AGENT)
            c.setRequestProperty("Accept-Language", "es,en;q=0.8")
            if (c.responseCode !in 200..299) throw IOException("Spotify respondió ${c.responseCode}")
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val raw = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?: throw IOException("No pude leer la lista. ¿Es pública?")
        val entity = try {
            JSONObject(raw).getJSONObject("props").getJSONObject("pageProps").getJSONObject("state").getJSONObject("data").getJSONObject("entity")
        } catch (e: Exception) {
            throw IOException("Spotify cambió su página y no pude leer la lista")
        }
        val list = entity.optJSONArray("trackList") ?: JSONArray()
        val tracks = (0 until list.length()).mapNotNull {
            val t = list.getJSONObject(it)
            val title = t.optString("title").trim()
            if (title.isEmpty()) null else Track(title, t.optString("subtitle").replace('\u00a0', ' ').trim())
        }
        if (tracks.isEmpty()) throw IOException("La lista no tiene canciones visibles")
        val name = entity.optString("name").ifBlank { entity.optString("title") }.ifBlank { "Playlist de Spotify" }
        return Source(name, tracks)
    }

    /**
     * A file from Spotify's data download (YourLibrary.json, Playlist1.json…) or an
     * Exportify CSV. One file can hold several lists.
     */
    fun fromFile(fileName: String, text: String): List<Source> {
        val body = text.trimStart('\uFEFF').trim()
        val found = if (body.startsWith("{")) fromJson(JSONObject(body)) else fromCsv(fileName, body)
        if (found.none { it.tracks.isNotEmpty() }) throw IOException("No encontré canciones en $fileName")
        return found.filter { it.tracks.isNotEmpty() }
    }

    private fun fromJson(o: JSONObject): List<Source> {
        val out = mutableListOf<Source>()
        o.optJSONArray("tracks")?.let { a ->
            val tracks = (0 until a.length()).mapNotNull {
                val t = a.optJSONObject(it) ?: return@mapNotNull null
                val title = t.optString("track").trim()
                if (title.isEmpty()) null else Track(title, t.optString("artist").trim())
            }
            out += Source("Canciones favoritas de Spotify", tracks, favorites = true)
        }
        o.optJSONArray("playlists")?.let { all ->
            for (i in 0 until all.length()) {
                val p = all.getJSONObject(i)
                val items = p.optJSONArray("items") ?: continue
                val tracks = (0 until items.length()).mapNotNull {
                    val t = items.optJSONObject(it)?.optJSONObject("track") ?: return@mapNotNull null
                    val title = t.optString("trackName").trim()
                    if (title.isEmpty()) null else Track(title, t.optString("artistName").trim())
                }
                out += Source(p.optString("name").ifBlank { "Playlist de Spotify" }, tracks)
            }
        }
        return out
    }

    private fun fromCsv(fileName: String, text: String): List<Source> {
        val rows = csv(text)
        val header = rows.firstOrNull()?.map { it.trim().lowercase() } ?: return emptyList()
        val title = header.indexOfFirst { it == "track name" || it == "title" || it == "song" || it == "name" || it == "track" }
        val artist = header.indexOfFirst { it.startsWith("artist") }
        if (title < 0) throw IOException("El CSV no tiene una columna de canciones")
        val tracks = rows.drop(1).mapNotNull {
            val t = it.getOrNull(title)?.trim().orEmpty()
            if (t.isEmpty()) null else Track(t, if (artist >= 0) it.getOrNull(artist)?.trim().orEmpty() else "")
        }
        val name = fileName.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Playlist de Spotify" }
        val liked = Regex("liked|favor|gusta", RegexOption.IGNORE_CASE).containsMatchIn(name)
        return listOf(Source(name, tracks, favorites = liked))
    }

    /** Comma separated rows, with quotes around fields that hold commas or line breaks. */
    private fun csv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && text.getOrNull(i + 1) == '"' -> {
                    field.append('"')
                    i++
                }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> {
                    row.add(field.toString())
                    field.clear()
                }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && text.getOrNull(i + 1) == '\n') i++
                    row.add(field.toString())
                    field.clear()
                    if (row.any { it.isNotEmpty() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> field.append(ch)
            }
            i++
        }
        row.add(field.toString())
        if (row.any { it.isNotEmpty() }) rows.add(row)
        return rows
    }

    // ---------------------------------------------------------------- matching

    private fun norm(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("\\(.*?\\)|\\[.*?]"), " ")
        .replace(Regex("\\s-\\s.*$"), " ")
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** The best result for a song, or null when nothing looks like it: a wrong song is worse than none. */
    private fun pick(track: Track, results: List<Song>): Song? {
        val title = norm(track.title)
        val artist = norm(track.artist.split(',', ';').first())
        var best: Song? = null
        var bestScore = 0
        for (r in results) {
            val found = norm(r.title)
            val same = found == title
            val close = same || (title.length > 2 && found.length > 2 && (found.contains(title) || title.contains(found)))
            val byArtist = artist.isNotEmpty() && norm(r.subtitle).contains(artist)
            if (!close || !(byArtist || same)) continue
            val score = (if (same) 2 else 1) + (if (byArtist) 2 else 0)
            if (score > bestScore) {
                best = r
                bestScore = score
            }
        }
        return best
    }

    // ---------------------------------------------------------------- importing

    fun cancel() {
        job?.cancel()
    }

    /** Looks every song up, then saves what was found as a playlist, or as likes. */
    fun start(context: Context, source: Source, asLiked: Boolean) {
        if (running) return
        val total = source.tracks.size
        progress = ImportProgress(source.name, "Buscando canciones", total, 0, 0)
        job = scope.launch {
            val matched = arrayOfNulls<Song>(total)
            var done = 0
            var found = 0
            var failed: String? = null
            try {
                coroutineScope {
                    val gate = Semaphore(3)
                    source.tracks.forEachIndexed { i, track ->
                        launch {
                            gate.withPermit {
                                val song = try {
                                    val results = withContext(Dispatchers.IO) { Core.songs("${track.title} ${track.artist}".trim()) }
                                    pick(track, results)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    null
                                }
                                matched[i] = song
                                done++
                                if (song != null) found++
                                progress = ImportProgress(source.name, "Buscando canciones", total, done, found)
                            }
                        }
                    }
                }
                val songs = matched.filterNotNull().distinctBy { it.id }
                val missing = source.tracks.filterIndexed { i, _ -> matched[i] == null }
                if (songs.isEmpty()) throw IOException("No encontré ninguna de las canciones en YouTube Music")
                progress = ImportProgress(source.name, "Guardando en YouTube Music", total, done, found, missing)
                if (asLiked) {
                    var liked = 0
                    coroutineScope {
                        val gate = Semaphore(2)
                        songs.forEach { song ->
                            launch {
                                gate.withPermit {
                                    try {
                                        withContext(Dispatchers.IO) { Core.change("like", song.id) }
                                        Store.setLiked(song, true)
                                        liked++
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        // One refused like does not stop the rest.
                                    }
                                    progress = ImportProgress(source.name, "Guardando en YouTube Music", total, done, found, missing)
                                }
                            }
                        }
                    }
                    if (liked == 0) throw IOException("YouTube no aceptó los me gusta")
                    progress = ImportProgress(source.name, "Listo: $liked canciones en Música que te gustó", total, done, found, missing, finished = true)
                } else {
                    withContext(Dispatchers.IO) { Core.createPlaylist(source.name, songs.map { it.id }) }
                    progress = ImportProgress(source.name, "Listo: playlist creada con ${songs.size} canciones", total, done, found, missing, finished = true)
                }
            } catch (e: CancellationException) {
                progress = ImportProgress(source.name, "Importación cancelada", total, done, found, finished = true)
                throw e
            } catch (e: Exception) {
                failed = e.message ?: "Falló la importación"
                progress = ImportProgress(source.name, "No se pudo importar: $failed", total, done, found, finished = true)
            }
        }
    }

    fun dismiss() {
        if (progress?.finished == true) progress = null
    }
}
