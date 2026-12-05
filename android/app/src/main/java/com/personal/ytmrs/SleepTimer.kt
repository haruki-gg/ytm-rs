package com.personal.ytmrs

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** Pauses the music after a while, or when the song ends. Works on the service's player. */
@OptIn(UnstableApi::class)
object SleepTimer {
    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null

    /** When it will pause, in milliseconds since 1970; 0 without a time set. */
    var endsAt by mutableLongStateOf(0L)
        private set
    var endOfSong by mutableStateOf(false)
        private set

    private val fire = Runnable {
        player?.pause()
        endsAt = 0L
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) cancel()
        }
    }

    fun attach(service: ExoPlayer) {
        player = service
        service.addListener(listener)
    }

    fun detach() {
        cancel()
        player?.removeListener(listener)
        player = null
    }

    fun after(minutes: Int) {
        cancel()
        val wait = minutes * 60_000L
        endsAt = System.currentTimeMillis() + wait
        handler.postDelayed(fire, wait)
    }

    fun atEndOfSong() {
        cancel()
        endOfSong = true
        player?.pauseAtEndOfMediaItems = true
    }

    fun cancel() {
        handler.removeCallbacks(fire)
        endsAt = 0L
        endOfSong = false
        player?.pauseAtEndOfMediaItems = false
    }

    fun label(): String = when {
        endOfSong -> "Temporizador: al terminar la canción"
        endsAt > 0L -> "Temporizador: ${maxOf(1L, (endsAt - System.currentTimeMillis() + 59_999) / 60_000)} min"
        else -> "Temporizador de apagado"
    }
}
