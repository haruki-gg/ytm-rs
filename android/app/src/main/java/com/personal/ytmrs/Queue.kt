package com.personal.ytmrs

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import org.json.JSONArray
import org.json.JSONObject

/** The song a queue entry stands for. */
fun MediaItem.toSong(): Song {
    val data = mediaMetadata
    return Song(mediaId, data.title?.toString().orEmpty(), data.artist?.toString().orEmpty(), data.artworkUri?.toString().orEmpty())
}

/**
 * The queue, where it was and how it was playing, kept on the phone: the next time the app opens
 * it is as it was left, paused. Songs are kept as the queue shows them, not their stream addresses.
 */
object QueueMemory {
    /** A very long radio is cut to this many songs around the one playing. */
    private const val LIMIT = 300

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("queue", Context.MODE_PRIVATE)

    fun save(context: Context, player: Player) {
        val edit = prefs(context).edit()
        val total = player.mediaItemCount
        if (total == 0) {
            edit.clear().apply()
            return
        }
        val at = player.currentMediaItemIndex
        val from = if (total > LIMIT) maxOf(0, at - 20) else 0
        val items = JSONArray()
        for (i in from until minOf(total, from + LIMIT)) {
            val song = player.getMediaItemAt(i).toSong()
            items.put(JSONObject().put("id", song.id).put("title", song.title).put("subtitle", song.subtitle).put("thumbnail", song.thumbnail))
        }
        // A queue that had finished starts again from the top of its last song.
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L)
        edit.putString("items", items.toString())
            .putInt("index", at - from)
            .putLong("position", position)
            .putBoolean("radio", Autoplay.on)
            .putBoolean("shuffle", player.shuffleModeEnabled)
            .putInt("repeat", player.repeatMode)
            .apply()
    }

    /** The saved queue and the place in it; null when there is none. */
    fun load(context: Context): MediaSession.MediaItemsWithStartPosition? {
        val p = prefs(context)
        val json = p.getString("items", null) ?: return null
        val songs = runCatching {
            val a = JSONArray(json)
            List(a.length()) {
                val o = a.getJSONObject(it)
                Song(o.getString("id"), o.getString("title"), o.getString("subtitle"), o.getString("thumbnail"))
            }
        }.getOrNull()
        if (songs.isNullOrEmpty()) return null
        // The same address the service gives the songs a controller adds.
        val items = songs.map { it.toMediaItem().buildUpon().setUri("ytm://track/${it.id}").build() }
        return MediaSession.MediaItemsWithStartPosition(items, p.getInt("index", 0).coerceIn(0, items.lastIndex), p.getLong("position", 0L).coerceAtLeast(0L))
    }

    /** Puts the saved queue in [player], ready but not playing. Does nothing when it already has songs. */
    fun restore(context: Context, player: Player) {
        if (player.mediaItemCount > 0) return
        val saved = load(context) ?: return
        val p = prefs(context)
        player.repeatMode = p.getInt("repeat", Player.REPEAT_MODE_OFF)
        player.shuffleModeEnabled = p.getBoolean("shuffle", false)
        player.setMediaItems(saved.mediaItems, saved.startIndex, saved.startPositionMs)
        player.prepare()
        // Set after the queue, whose loading must not start looking for songs by itself.
        Autoplay.on = p.getBoolean("radio", false)
    }
}
