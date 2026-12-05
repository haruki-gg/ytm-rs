package com.personal.ytmrs

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val PIECE = 512 * 1024L
private const val TRIES = 3
/** The most liked songs the automatic downloads keep. */
private const val LIKED_LIMIT = 200

/** The id of the pseudo-list of songs downloaded one by one. */
const val SINGLES = "downloads"

/** A playlist being downloaded: [done] of [total] songs are on the phone, [failed] could not be. */
data class ListJob(val list: Song, val total: Int, val done: Int, val failed: Int)

/**
 * Songs saved in the app's private storage, to play without a connection. What was asked for is
 * written down until it is done: if the app is closed or the connection goes, it is taken up
 * again the next time the app opens.
 */
object Downloads {
    private var folder: File? = null
    private var app: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<String, Job>()
    private val gate = Semaphore(3)

    var active by mutableStateOf(emptySet<String>())
        private set

    /** The playlists being downloaded, by id. */
    var lists by mutableStateOf(emptyMap<String, ListJob>())
        private set

    /** How much of each song being downloaded is on the phone, in percent. */
    var progress by mutableStateOf(emptyMap<String, Int>())
        private set

    /** Songs asked for on their own and not yet saved. */
    var queued by mutableStateOf(emptyList<Song>())
        private set

    private var queuedLists = emptyList<SavedList>()

    fun busy() = active.isNotEmpty() || lists.isNotEmpty()

    /** What the downloads notification says. */
    fun summary(): String {
        val total = lists.values.sumOf { it.total } + active.size
        val done = lists.values.sumOf { it.done + it.failed }
        return if (total <= 1) "1 canción" else "$done de $total canciones"
    }

    private fun blocked() = Settings.wifiOnly && Net.metered()

    private fun toast(text: String) {
        app?.let { Toast.makeText(it, text, Toast.LENGTH_LONG).show() }
    }

    /** Covers are fetched now, to be there without a connection. */
    private fun keepCovers(context: Context, songs: List<Song>) {
        songs.map { it.thumbnail }.filter { it.isNotEmpty() }.distinct().forEach {
            context.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build())
        }
    }

    fun init(context: Context) {
        if (folder != null) return
        app = context.applicationContext
        folder = File(context.filesDir, "downloads").apply { mkdirs() }
        readPending()
    }

    // ------------------------------------------------------------ what is still to be done

    private fun prefs() = app?.getSharedPreferences("pending", Context.MODE_PRIVATE)

    private fun json(song: Song) = JSONObject().put("id", song.id).put("title", song.title).put("subtitle", song.subtitle).put("thumbnail", song.thumbnail)

    private fun song(o: JSONObject) = Song(o.getString("id"), o.getString("title"), o.getString("subtitle"), o.getString("thumbnail"))

    private fun songs(a: JSONArray) = List(a.length()) { song(a.getJSONObject(it)) }

    private fun readPending() {
        val p = prefs() ?: return
        queued = runCatching { songs(JSONArray(p.getString("songs", "[]"))) }.getOrDefault(emptyList())
        queuedLists = runCatching {
            val a = JSONArray(p.getString("lists", "[]"))
            List(a.length()) {
                val o = a.getJSONObject(it)
                SavedList(song(o.getJSONObject("list")), songs(o.getJSONArray("songs")))
            }
        }.getOrDefault(emptyList())
    }

    private fun writePending() {
        val lists = JSONArray(queuedLists.map { JSONObject().put("list", json(it.list)).put("songs", JSONArray(it.songs.map { s -> json(s) })) })
        prefs()?.edit()?.putString("songs", JSONArray(queued.map { json(it) }).toString())?.putString("lists", lists.toString())?.apply()
    }

    private fun forgetSong(id: String) {
        queued = queued.filter { it.id != id }
        writePending()
    }

    private fun forgetList(id: String) {
        queuedLists = queuedLists.filter { it.list.id != id }
        writePending()
    }

    /** Takes up what was left undone. */
    fun resumePending() {
        val context = app ?: return
        if (blocked() || !Net.online) return
        queued.forEach { start(context, it, quiet = true) }
        queuedLists.forEach { startList(context, it.list, it.songs, quiet = true) }
    }

    // ------------------------------------------------------------ downloading

    fun file(id: String): File? = folder?.let { File(it, id) }?.takeIf { it.isFile }

    fun start(context: Context, song: Song, quiet: Boolean = false) {
        val dir = folder ?: return
        if (song.id in active) return
        val app = context.applicationContext
        if (file(song.id) != null) {
            Store.setDownload(song, true)
            forgetSong(song.id)
            if (!quiet) toast("Descargada: ${song.title}")
            return
        }
        queued = queued.filter { it.id != song.id } + song
        writePending()
        if (blocked()) {
            if (!quiet) toast("Se descargará cuando haya Wi-Fi")
            return
        }
        active = active + song.id
        DownloadService.start(app)
        keepCovers(app, listOf(song))
        if (!quiet) toast("Descargando…")
        jobs["song:${song.id}"] = scope.launch {
            try {
                gate.withPermit { saveRetrying(dir, song.id) }
                Store.setDownload(song, true)
                forgetSong(song.id)
                if (!quiet) toast("Descargada: ${song.title}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without a connection it stays written down.
                if (!blocked() && Net.online) forgetSong(song.id)
                toast("No se pudo descargar: ${e.message}")
            } finally {
                active = active - song.id
                progress = progress - song.id
                jobs.remove("song:${song.id}")
            }
        }
    }

    fun cancelSong(id: String) {
        forgetSong(id)
        jobs["song:$id"]?.cancel()
    }

    fun remove(song: Song) {
        Store.setDownload(song, false)
        // A song that belongs to a downloaded playlist stays on the phone.
        if (!Store.keeps(song.id)) file(song.id)?.delete()
    }

    /**
     * Downloads every song of a playlist, a few at a time. Songs already on the phone are
     * skipped. What got saved is kept even if some failed or the download is cancelled.
     */
    fun startList(context: Context, list: Song, songs: List<Song>, quiet: Boolean = false) {
        val dir = folder ?: return
        if (list.id in lists || songs.isEmpty()) return
        val app = context.applicationContext
        queuedLists = queuedLists.filter { it.list.id != list.id } + SavedList(list, songs)
        writePending()
        if (blocked() && songs.any { file(it.id) == null }) {
            if (!quiet) toast("Se descargará cuando haya Wi-Fi")
            return
        }
        lists = lists + (list.id to ListJob(list, songs.size, 0, 0))
        DownloadService.start(app)
        keepCovers(app, songs + list)
        if (!quiet) toast("Descargando ${songs.size} canciones…")
        jobs[list.id] = scope.launch {
            var done = 0
            var failed = 0
            try {
                coroutineScope {
                    songs.forEach { song ->
                        launch {
                            gate.withPermit {
                                var ok = file(song.id) != null
                                if (!ok) {
                                    try {
                                        saveRetrying(dir, song.id)
                                        ok = true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        ok = false
                                    }
                                }
                                progress = progress - song.id
                                if (ok) done++ else failed++
                                lists = lists + (list.id to ListJob(list, songs.size, done, failed))
                            }
                        }
                    }
                }
            } finally {
                val cancelled = !isActive
                val have = songs.filter { file(it.id) != null }
                val before = Store.savedLists.firstOrNull { it.list.id == list.id }?.songs.orEmpty()
                if (have.isNotEmpty()) {
                    Store.saveList(list, have)
                    // Songs that left the list, and nothing else keeps.
                    before.forEach { if (!Store.keeps(it.id)) file(it.id)?.delete() }
                }
                if (cancelled || failed == 0 || (!blocked() && Net.online)) forgetList(list.id)
                lists = lists - list.id
                jobs.remove(list.id)
                if (!quiet) {
                    toast(
                        when {
                            cancelled -> "Descarga cancelada"
                            have.isEmpty() -> "No se pudo descargar la playlist"
                            failed == 0 -> "Playlist descargada: ${list.title}"
                            else -> "Descargadas ${have.size} de ${songs.size} canciones"
                        },
                    )
                }
            }
        }
    }

    fun cancelList(id: String) {
        forgetList(id)
        jobs[id]?.cancel()
    }

    /** Deletes a downloaded playlist, and the songs nothing else keeps. */
    fun removeList(id: String) {
        forgetList(id)
        val gone = Store.savedLists.firstOrNull { it.list.id == id } ?: return
        Store.dropList(id)
        gone.songs.forEach { if (!Store.keeps(it.id)) file(it.id)?.delete() }
    }

    /** With the automatic downloads on, the liked songs are kept on the phone, over Wi-Fi only. */
    fun syncLiked(likes: List<Song>) {
        val context = app ?: return
        if (!Settings.autoLiked || !Net.online || Net.metered() || likes.isEmpty()) return
        val songs = likes.take(LIKED_LIMIT)
        val have = Store.savedLists.firstOrNull { it.list.id == "LM" }?.songs.orEmpty().map { it.id }
        if (have == songs.map { it.id } && songs.all { file(it.id) != null }) return
        startList(context, Song("LM", "Canciones que te gustan", "Playlist automática", ""), songs, quiet = true)
    }

    /** A weak signal often fails once: a few tries, a little further apart each time. */
    private suspend fun saveRetrying(dir: File, id: String) {
        var tried = 0
        while (true) {
            try {
                withContext(Dispatchers.IO) { save(dir, id) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tried++
                if (tried >= TRIES || blocked()) throw e
                delay(2_000L * tried)
            }
        }
    }

    private fun save(dir: File, id: String) {
        val part = File(dir, "$id.part")
        try {
            fetch(id, part)
            if (!part.renameTo(File(dir, id))) throw java.io.IOException("no se pudo guardar")
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    private fun fetch(id: String, into: File) {
        val info = Core.resolve(id)
        Loudness.remember(id, info.loudness)
        into.outputStream().use { out ->
            var at = 0L
            while (at < info.size) {
                if (blocked()) throw java.io.IOException("se perdió el Wi-Fi")
                val end = minOf(info.size, at + PIECE) - 1
                val c = URL("${info.url}&range=$at-$end").openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 15_000
                    c.readTimeout = 20_000
                    c.setRequestProperty("User-Agent", info.userAgent)
                    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                    val copied = c.inputStream.use { it.copyTo(out) }
                    if (copied != end - at + 1) throw java.io.IOException("descarga incompleta")
                } finally {
                    c.disconnect()
                }
                at = end + 1
                val percent = (at * 100 / info.size).toInt()
                scope.launch { progress = progress + (id to percent) }
            }
        }
    }
}
