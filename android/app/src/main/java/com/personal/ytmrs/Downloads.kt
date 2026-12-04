package com.personal.ytmrs

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val PIECE = 512 * 1024L

/** Songs saved in the app's private storage, to play without a connection. */
object Downloads {
    private var folder: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    var active by mutableStateOf(emptySet<String>())
        private set

    fun init(context: Context) {
        folder = File(context.filesDir, "downloads").apply { mkdirs() }
    }

    fun file(id: String): File? = folder?.let { File(it, id) }?.takeIf { it.isFile }

    fun start(context: Context, song: Song) {
        val dir = folder ?: return
        if (song.id in active) return
        val app = context.applicationContext
        active = active + song.id
        Toast.makeText(app, "Descargando…", Toast.LENGTH_SHORT).show()
        scope.launch {
            val part = File(dir, "${song.id}.part")
            val message = try {
                withContext(Dispatchers.IO) {
                    fetch(song.id, part)
                    if (!part.renameTo(File(dir, song.id))) throw java.io.IOException("no se pudo guardar")
                }
                Store.setDownload(song, true)
                "Descargada: ${song.title}"
            } catch (e: Exception) {
                part.delete()
                "No se pudo descargar: ${e.message}"
            }
            active = active - song.id
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    fun remove(song: Song) {
        file(song.id)?.delete()
        Store.setDownload(song, false)
    }

    private fun fetch(id: String, into: File) {
        val info = Core.resolve(id)
        into.outputStream().use { out ->
            var at = 0L
            while (at < info.size) {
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
