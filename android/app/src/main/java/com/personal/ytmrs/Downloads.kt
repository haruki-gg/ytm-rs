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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val PIECE = 512 * 1024L

/** The id of the pseudo-list of songs downloaded one by one. */
const val SINGLES = "downloads"

/** A playlist being downloaded: [done] of [total] songs are on the phone, [failed] could not be. */
data class ListJob(val list: Song, val total: Int, val done: Int, val failed: Int)

/** Songs saved in the app's private storage, to play without a connection. */
object Downloads {
    private var folder: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<String, Job>()
    var active by mutableStateOf(emptySet<String>())
        private set

    /** The playlists being downloaded, by id. */
    var lists by mutableStateOf(emptyMap<String, ListJob>())
        private set

    fun busy() = active.isNotEmpty() || lists.isNotEmpty()

    /** What the downloads notification says. */
    fun summary(): String {
        val total = lists.values.sumOf { it.total } + active.size
        val done = lists.values.sumOf { it.done + it.failed }
        return if (total <= 1) "1 canción" else "$done de $total canciones"
    }

    private fun blocked() = Settings.wifiOnly && Net.metered()

    /** Covers are fetched now, to be there without a connection. */
    private fun keepCovers(context: Context, songs: List<Song>) {
        songs.map { it.thumbnail }.filter { it.isNotEmpty() }.distinct().forEach {
            context.imageLoader.enqueue(ImageRequest.Builder(context).data(it).build())
        }
    }

    fun init(context: Context) {
        folder = File(context.filesDir, "downloads").apply { mkdirs() }
    }

    fun file(id: String): File? = folder?.let { File(it, id) }?.takeIf { it.isFile }

    fun start(context: Context, song: Song) {
        val dir = folder ?: return
        if (song.id in active) return
        val app = context.applicationContext
        if (file(song.id) != null) {
            Store.setDownload(song, true)
            Toast.makeText(app, "Descargada: ${song.title}", Toast.LENGTH_SHORT).show()
            return
        }
        if (blocked()) {
            Toast.makeText(app, "Estás con datos móviles: las descargas esperan Wi-Fi (Ajustes)", Toast.LENGTH_LONG).show()
            return
        }
        active = active + song.id
        DownloadService.start(app)
        keepCovers(app, listOf(song))
        Toast.makeText(app, "Descargando…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val message = try {
                withContext(Dispatchers.IO) { save(dir, song.id) }
                Store.setDownload(song, true)
                "Descargada: ${song.title}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "No se pudo descargar: ${e.message}"
            }
            active = active - song.id
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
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
    fun startList(context: Context, list: Song, songs: List<Song>) {
        val dir = folder ?: return
        if (list.id in lists || songs.isEmpty()) return
        val app = context.applicationContext
        if (blocked() && songs.any { file(it.id) == null }) {
            Toast.makeText(app, "Estás con datos móviles: las descargas esperan Wi-Fi (Ajustes)", Toast.LENGTH_LONG).show()
            return
        }
        lists = lists + (list.id to ListJob(list, songs.size, 0, 0))
        DownloadService.start(app)
        keepCovers(app, songs + list)
        Toast.makeText(app, "Descargando ${songs.size} canciones…", Toast.LENGTH_SHORT).show()
        jobs[list.id] = scope.launch {
            var done = 0
            var failed = 0
            try {
                coroutineScope {
                    val gate = Semaphore(3)
                    songs.forEach { song ->
                        launch {
                            gate.withPermit {
                                var ok = file(song.id) != null
                                if (!ok) {
                                    try {
                                        withContext(Dispatchers.IO) { save(dir, song.id) }
                                        ok = true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        ok = false
                                    }
                                }
                                if (ok) done++ else failed++
                                lists = lists + (list.id to ListJob(list, songs.size, done, failed))
                            }
                        }
                    }
                }
            } finally {
                val cancelled = !isActive
                val have = songs.filter { file(it.id) != null }
                if (have.isNotEmpty()) Store.saveList(list, have)
                lists = lists - list.id
                jobs.remove(list.id)
                val message = when {
                    cancelled -> "Descarga cancelada"
                    have.isEmpty() -> "No se pudo descargar la playlist"
                    failed == 0 -> "Playlist descargada: ${list.title}"
                    else -> "Descargadas ${have.size} de ${songs.size} canciones"
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun cancelList(id: String) {
        jobs[id]?.cancel()
    }

    /** Deletes a downloaded playlist, and the songs nothing else keeps. */
    fun removeList(id: String) {
        val gone = Store.savedLists.firstOrNull { it.list.id == id } ?: return
        Store.dropList(id)
        gone.songs.forEach { if (!Store.keeps(it.id)) file(it.id)?.delete() }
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
            }
        }
    }
}
