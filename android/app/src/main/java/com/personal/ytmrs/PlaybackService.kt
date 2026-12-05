package com.personal.ytmrs

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession

/** After this many songs in a row that fail, playback stops instead of going through the whole queue. */
private const val MAX_FAILURES = 5

/** How often, while playing, the place in the song is saved. */
private const val SAVE_EVERY_MS = 15_000L

/** Keeps playing in the background, with the system's media notification. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    companion object {
        /** The sound's session, which the phone's equalizer works on. */
        var audioSession = 0
            private set
    }

    private var mix: AudioMix? = null
    private var session: MediaLibrarySession? = null
    private var auto: AutoLibrary? = null
    private var focusListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    /** The song already sent to the account's history, until another one starts. */
    private var reported: String? = null

    /** Half a minute of a song counts as having played it. */
    private val report = Runnable {
        val player = session?.player ?: return@Runnable
        val id = player.currentMediaItem?.mediaId ?: return@Runnable
        if (!player.isPlaying || id == reported || !Settings.reportHistory || !Account.signedIn()) return@Runnable
        reported = id
        // A report that fails is only that song missing from the history.
        Thread { runCatching { Core.reportPlay(id) } }.start()
    }
    private val handler = Handler(Looper.getMainLooper())
    private var failures = 0

    private val save = Runnable { session?.player?.let { QueueMemory.save(this, it) } }
    private val tick = object : Runnable {
        override fun run() {
            save.run()
            handler.postDelayed(this, SAVE_EVERY_MS)
        }
    }

    /** The streams of the next two songs are asked for now, so they start without a wait. */
    private fun warmNext(player: Player) {
        val timeline = player.currentTimeline
        if (!player.playWhenReady || timeline.isEmpty) return
        val ids = mutableListOf<String>()
        var at = player.currentMediaItemIndex
        repeat(2) {
            if (at == C.INDEX_UNSET) return@repeat
            at = timeline.getNextWindowIndex(at, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            if (at != C.INDEX_UNSET) ids += player.getMediaItemAt(at).mediaId
        }
        prefetchStreams(ids)
    }

    private val watcher = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED)) {
                PlayerWidget.update(this@PlaybackService)
            }
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                warmNext(player)
            }
            // Saved a moment after the last change, so a burst of them is one write.
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                )
            ) {
                handler.removeCallbacks(save)
                handler.postDelayed(save, 800)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            reported = null
            handler.removeCallbacks(report)
            if (session?.player?.isPlaying == true) handler.postDelayed(report, 30_000)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(tick)
            handler.removeCallbacks(report)
            if (isPlaying) handler.postDelayed(report, 30_000)
            if (isPlaying) {
                failures = 0
                handler.postDelayed(tick, SAVE_EVERY_MS)
            }
        }

        /** A song that cannot play does not stop the music: the next one starts. */
        override fun onPlayerError(error: PlaybackException) {
            val player = session?.player ?: return
            // What was kept of a song that failed may be wrong: it is taken again from the start.
            player.currentMediaItem?.mediaId?.let { AudioCache.forget(this@PlaybackService, it) }
            // A song that fails to load while only waiting (after a restart) is dealt with when it is played.
            if (!player.playWhenReady) return
            val title = player.currentMediaItem?.mediaMetadata?.title ?: "la canción"
            failures++
            if (failures > MAX_FAILURES || !player.hasNextMediaItem()) {
                Toast.makeText(this@PlaybackService, "No se pudo reproducir «$title»", Toast.LENGTH_LONG).show()
                return
            }
            Toast.makeText(this@PlaybackService, "No se pudo reproducir «$title»: sigue la siguiente", Toast.LENGTH_SHORT).show()
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Store.init(this)
        Loudness.init(this)
        Downloads.init(this)
        // Downloaded songs are read from their file; the rest go through the cache on the phone.
        val cached = CacheDataSource.Factory()
            .setCache(AudioCache.get(this))
            .setUpstreamDataSourceFactory(DataSource.Factory { YouTubeDataSource() })
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            // The data saver's audio is kept apart: it is another file.
            .setCacheKeyFactory { spec ->
                val id = spec.uri.lastPathSegment
                if (id != null && lowQuality(id)) "${spec.uri}#low" else spec.uri.toString()
            }
        val sources = DataSource.Factory { RoutingDataSource(YouTubeDataSource(), cached.createDataSource()) }
        // More audio is read ahead than the default, so a weak signal does not cut the music.
        val buffering = DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 90_000, 2_500, 5_000).build()
        val player = ExoPlayer.Builder(this)
            .setLoadControl(buffering)
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        // With audio focus, calls and other apps' sound pause the music; Ajustes can turn that off.
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player.setAudioAttributes(attributes, Settings.pauseForOthers)
        val soundId = getSystemService(AudioManager::class.java).generateAudioSessionId()
        if (soundId > 0) {
            player.setAudioSessionId(soundId)
            audioSession = soundId
            announceSound(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        }
        player.setPlaybackSpeed(Settings.speed)
        val focus = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Settings.FOCUS) player.setAudioAttributes(attributes, Settings.pauseForOthers)
            if (key == Settings.SPEED) player.setPlaybackSpeed(Settings.speed)
        }
        // The crossfade's second player: the same sound and sources, and it asks for no focus.
        mix = AudioMix(player) {
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
                .also {
                    it.setAudioAttributes(attributes, false)
                    if (soundId > 0) it.setAudioSessionId(soundId)
                }
        }.also { it.start() }
        focusListener = focus
        Settings.listen(focus)
        SleepTimer.attach(player)
        Autoplay.attach(player)
        // The queue as it was left; the watcher starts after it so loading it is not saved over itself.
        QueueMemory.restore(this, player)
        player.addListener(watcher)

        // Tapping the notification opens the app on the player.
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().also { it.setSmallIcon(R.drawable.ic_stat_music) })
        val library = AutoLibrary(applicationContext)
        auto = library
        session = MediaLibrarySession.Builder(this, player, library).setSessionActivity(open).build()
        PlayerWidget.player = player
        PlayerWidget.update(this)
    }

    /** Tells equalizer apps about this app's sound. */
    private fun announceSound(action: String) {
        sendBroadcast(
            Intent(action)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSession)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        // Before the radio is stopped and the player released: the queue is kept as it is.
        session?.player?.let { QueueMemory.save(this, it) }
        focusListener?.let { Settings.unlisten(it) }
        focusListener = null
        SleepTimer.detach()
        mix?.release()
        mix = null
        PlayerWidget.player = null
        PlayerWidget.update(this)
        if (audioSession > 0) announceSound(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        audioSession = 0
        Autoplay.detach()
        auto?.release()
        auto = null
        session?.run {
            player.removeListener(watcher)
            player.release()
            release()
        }
        session = null
        AudioCache.release()
        super.onDestroy()
    }
}
