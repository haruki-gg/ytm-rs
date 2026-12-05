package com.personal.ytmrs

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val CHUNK = 512 * 1024L
private const val LIFETIME_MS = 60 * 60 * 1000L

private val cache = ConcurrentHashMap<String, Pair<StreamInfo, Long>>()

private val quality = ConcurrentHashMap<String, Boolean>()

/** Whether [id] plays in the data saver's quality: decided once, so a song never changes midway. */
fun lowQuality(id: String): Boolean = quality.getOrPut(id) { Settings.dataSaver }

private fun resolve(id: String): StreamInfo {
    val now = System.currentTimeMillis()
    cache[id]?.let { (info, at) -> if (now - at < LIFETIME_MS) return info }
    return Core.resolve(id, lowQuality(id)).also {
        cache[id] = it to now
        Loudness.remember(id, it.loudness)
    }
}

private val warming = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
private val warmer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "ytm-warm").apply { isDaemon = true } }

/**
 * Asks for the stream addresses of the songs about to play, so that when their turn comes the
 * player does not wait for them. What is already known, or on the phone, is left alone.
 */
fun prefetchStreams(ids: List<String>) {
    for (id in ids) {
        if (Downloads.file(id) != null || cache[id]?.let { System.currentTimeMillis() - it.second < LIFETIME_MS } == true) continue
        if (!warming.add(id)) continue
        warmer.execute {
            try {
                resolve(id)
            } catch (e: Exception) {
                // The player asks again when it needs it.
            } finally {
                warming.remove(id)
            }
        }
    }
}

/**
 * Plays ytm://track/<videoId>: asks the Rust core for the stream's URL when playback
 * needs it, then reads it in ranges, as the desktop app does.
 */
@UnstableApi
class YouTubeDataSource : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var upstream: DataSource? = null
    private var uri: Uri? = null
    private var id = ""
    private var position = 0L
    private var end = 0L
    private var chunkLeft = 0L
    private var offline = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        id = dataSpec.uri.lastPathSegment ?: throw IOException("missing video id")
        val saved = Downloads.file(id)
        offline = saved != null
        if (saved != null) {
            val source = FileDataSource()
            listeners.forEach { source.addTransferListener(it) }
            upstream = source
            return source.open(DataSpec.Builder().setUri(Uri.fromFile(saved)).setPosition(dataSpec.position).setLength(dataSpec.length).build())
        }
        val info = resolve(id)
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) info.size else minOf(info.size, position + dataSpec.length)
        chunkLeft = 0
        return end - position
    }

    private fun openChunk() {
        closeUpstream()
        val info = resolve(id)
        val last = minOf(end, position + CHUNK) - 1
        val source = DefaultHttpDataSource.Factory().setUserAgent(info.userAgent).createDataSource()
        listeners.forEach { source.addTransferListener(it) }
        upstream = source
        try {
            source.open(DataSpec(Uri.parse("${info.url}&range=$position-$last")))
        } catch (e: IOException) {
            cache.remove(id) // The next try asks for a new URL.
            throw e
        }
        chunkLeft = last - position + 1
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (offline) return upstream!!.read(buffer, offset, length)
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (chunkLeft == 0L) openChunk()
        val n = upstream!!.read(buffer, offset, minOf(length.toLong(), chunkLeft).toInt())
        if (n == C.RESULT_END_OF_INPUT) {
            cache.remove(id)
            throw IOException("stream ended early")
        }
        position += n
        chunkLeft -= n
        return n
    }

    override fun getUri(): Uri? = uri

    private fun closeUpstream() {
        upstream?.close()
        upstream = null
    }

    override fun close() {
        uri = null
        closeUpstream()
    }
}
