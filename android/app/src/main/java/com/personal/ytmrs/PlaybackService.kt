package com.personal.ytmrs

import android.content.Intent
import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Keeps playing in the background, with the system's media notification. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var settingsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onCreate() {
        super.onCreate()
        val sources = DataSource.Factory { YouTubeDataSource() }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        // Mixing: no audio focus is asked for, so calls and other apps neither stop nor block the music.
        fun applyFocus() = player.setAudioAttributes(attributes, !Settings.of(this).getBoolean(Settings.MIX, false))
        applyFocus()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == Settings.MIX) applyFocus() }
        // Kept in a field: the preferences hold their listeners only weakly.
        settingsListener = listener
        Settings.of(this).registerOnSharedPreferenceChangeListener(listener)
        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            // A controller's items arrive without their URI: put it back.
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                mediaItems.map { it.buildUpon().setUri("ytm://track/${it.mediaId}").build() }.toMutableList(),
            )
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        settingsListener?.let { Settings.of(this).unregisterOnSharedPreferenceChangeListener(it) }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
