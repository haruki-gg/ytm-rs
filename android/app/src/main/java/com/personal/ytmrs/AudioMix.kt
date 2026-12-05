package com.personal.ytmrs

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/**
 * The service's volume: songs evened out, and the crossfade. The queue stays in the main player.
 * For the crossfade a second one plays the end of the song that is leaving, while the main one
 * already starts the next: [newPlayer] makes it, with the same sources and no audio focus.
 */
@OptIn(UnstableApi::class)
class AudioMix(private val main: ExoPlayer, private val newPlayer: () -> ExoPlayer) {
    private val handler = Handler(Looper.getMainLooper())
    /** Plays the end of the leaving song. */
    private var tail: ExoPlayer? = null
    private var tailOf: String? = null
    private var tailLevel = 1f
    /** The song coming in, while two are heard. */
    private var incoming: String? = null
    private var fadeStart = 0L
    private var fadeMs = 1L

    private val tick = object : Runnable {
        override fun run() {
            step()
            val wait = if (incoming != null || tail != null) 50L else if (main.isPlaying) 250L else 700L
            handler.postDelayed(this, wait)
        }
    }

    fun start() {
        handler.post(tick)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        drop()
    }

    private fun level(id: String?) = if (Settings.normalize && id != null) Loudness.gain(id) else 1f

    private fun drop() {
        tail?.release()
        tail = null
        tailOf = null
        incoming = null
    }

    private fun step() {
        val id = main.currentMediaItem?.mediaId
        if (incoming != null) {
            val t = ((SystemClock.elapsedRealtime() - fadeStart).toFloat() / fadeMs).coerceIn(0f, 1f)
            // Paused or changed by hand halfway: the leaving song just goes.
            if (t >= 1f || !main.playWhenReady || main.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || id != incoming) {
                drop()
                main.volume = level(id)
                return
            }
            main.volume = level(id) * t
            tail?.volume = tailLevel * (1f - t)
            return
        }
        main.volume = level(id)
        val fade = Settings.crossfade * 1000L
        val duration = main.duration
        val item = main.currentMediaItem
        if (fade == 0L || item == null || !main.isPlaying || duration == C.TIME_UNSET || duration < fade * 3 ||
            !main.hasNextMediaItem() || main.repeatMode == Player.REPEAT_MODE_ONE || SleepTimer.endOfSong
        ) {
            drop()
            return
        }
        val left = duration - main.currentPosition
        // Made ready a while before, so it starts without a gap.
        if (left <= fade + 8_000 && tailOf != item.mediaId) {
            drop()
            tail = newPlayer().also {
                it.setMediaItem(item, duration - fade)
                it.setPlaybackSpeed(main.playbackParameters.speed)
                it.prepare()
            }
            tailOf = item.mediaId
        } else if (left > fade + 8_000) {
            drop()
        }
        val out = tail ?: return
        if (left > fade || left < 1_500 || out.playbackState != Player.STATE_READY) return
        if (abs(out.currentPosition - main.currentPosition) > 500) out.seekTo(main.currentPosition)
        tailLevel = level(item.mediaId)
        out.volume = tailLevel
        out.play()
        fadeMs = maxOf(1L, (left / main.playbackParameters.speed).toLong())
        fadeStart = SystemClock.elapsedRealtime()
        main.volume = 0f
        main.seekToNextMediaItem()
        incoming = main.currentMediaItem?.mediaId
    }
}
