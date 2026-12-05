package com.personal.ytmrs

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * The audio of the songs played lately, on the phone: playing one again (or going back in it) does
 * not use the network, and a song that was heard whole plays without a connection. The oldest
 * are dropped when it grows past the size chosen in Ajustes. Android may also empty it when the phone is short of space.
 */
@OptIn(UnstableApi::class)
object AudioCache {
        private var cache: SimpleCache? = null

    /** The same address the player gives each song, which is also its key in the cache. */
    private fun key(id: String) = "ytm://track/$id"

    @Synchronized
    fun get(context: Context): SimpleCache {
        cache?.let { return it }
        val app = context.applicationContext
        return SimpleCache(File(app.cacheDir, "audio"), LeastRecentlyUsedCacheEvictor(Settings.cacheMb * 1024L * 1024), StandaloneDatabaseProvider(app)).also { cache = it }
    }

    /** Only one SimpleCache may use the folder: the playback service lets go of it when it ends. */
    @Synchronized
    fun release() {
        cache?.release()
        cache = null
    }

    /** Bytes the cache holds now. */
    fun size(context: Context): Long = get(context).cacheSpace

    /** Drops one song, such as one that failed to play: what was kept of it may be wrong. */
    @Synchronized
    fun forget(context: Context, id: String) {
        runCatching { get(context).removeResource(key(id)) }
        runCatching { get(context).removeResource(key(id) + "#low") }
    }

    @Synchronized
    fun clear(context: Context) {
        val c = get(context)
        for (key in c.keys.toList()) runCatching { c.removeResource(key) }
    }
}

/**
 * Songs downloaded to the phone are read from their file as they are; everything else goes
 * through the cache, which asks the network only for what it does not have.
 */
@UnstableApi
class RoutingDataSource(private val saved: DataSource, private val streamed: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        saved.addTransferListener(transferListener)
        streamed.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val id = dataSpec.uri.lastPathSegment
        val source = if (id != null && Downloads.file(id) != null) saved else streamed
        current = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current?.read(buffer, offset, length) ?: -1

    override fun getUri(): Uri? = current?.uri

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}
