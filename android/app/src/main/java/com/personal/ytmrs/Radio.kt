package com.personal.ytmrs

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(subtitle)
            .setArtworkUri(if (thumbnail.isEmpty()) null else Uri.parse(thumbnail)).build(),
    )
    .build()

/**
 * Radio: keeps the queue filling itself with similar songs when it runs low. It works on the
 * playback service's own player, so it goes on with the app's screen closed.
 */
object Autoplay {
    /** Whether the queue now playing has no end. */
    var on = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: Player? = null
    private var job: Job? = null

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Skipping while paused (from the notification or a headset too) starts the song.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) player?.play()
            record()
            extend()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            record()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) extend()
        }
    }

    private fun record() {
        val p = player ?: return
        if (p.isPlaying) p.currentMediaItem?.let { Store.played(it.toSong()) }
    }

    fun attach(service: Player) {
        player = service
        service.addListener(listener)
    }

    fun detach() {
        stop()
        player?.removeListener(listener)
        player = null
    }

    /** Something else was picked: what was being looked up no longer belongs in the queue. */
    fun stop() {
        on = false
        job?.cancel()
        job = null
    }

    /** [song] has just been asked to play: after it come similar songs mixed with [rest]. */
    fun start(song: Song, rest: List<Song>) {
        stop()
        on = true
        job = scope.launch {
            try {
                val mix = withContext(Dispatchers.IO) { Core.songInfo(song.id) }.mix.filter { Store.recommended(it) }
                val seen = mutableSetOf(song.id)
                val queue = mutableListOf<Song>()
                val similar = mix.iterator()
                val row = rest.iterator()
                // One similar song, one from the row, and so on.
                while (similar.hasNext() || row.hasNext()) {
                    if (similar.hasNext()) {
                        val next = similar.next()
                        if (seen.add(next.id)) queue.add(next)
                    }
                    if (row.hasNext()) {
                        val next = row.next()
                        if (seen.add(next.id)) queue.add(next)
                    }
                }
                val p = player
                // Still the same song: nothing else was picked in the meantime.
                if (p != null && p.mediaItemCount > 0 && p.getMediaItemAt(0).mediaId == song.id) append(p, queue)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the mix it plays the song and tries again when the queue runs low.
            }
            job = null
            extend()
        }
    }

    /** When the queue runs low, adds songs similar to the last ones queued. */
    private fun extend() {
        val p = player ?: return
        if (!on || job?.isActive == true || p.mediaItemCount == 0) return
        if (p.mediaItemCount - p.currentMediaItemIndex > 4) return
        val seeds = (p.mediaItemCount - 1 downTo maxOf(0, p.mediaItemCount - 3)).map { p.getMediaItemAt(it).mediaId }
        job = scope.launch {
            try {
                for (seed in seeds) {
                    val mix = withContext(Dispatchers.IO) { Core.songInfo(seed) }.mix
                    val have = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
                    val more = mix.filter { it.id !in have && Store.recommended(it) }
                    if (more.isNotEmpty()) {
                        append(p, more)
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No connection: the next song change tries again.
            }
            job = null
        }
    }

    /** Adds songs at the end; a queue that had already run out goes on with the first of them. */
    private fun append(p: Player, songs: List<Song>) {
        if (songs.isEmpty()) return
        val ended = p.playbackState == Player.STATE_ENDED
        val first = p.mediaItemCount
        // Added on the player itself, so the address a controller's songs get is put here.
        p.addMediaItems(songs.map { it.toMediaItem().buildUpon().setUri("ytm://track/${it.id}").build() })
        if (ended) {
            p.seekTo(first, 0L)
            p.play()
        }
    }
}
