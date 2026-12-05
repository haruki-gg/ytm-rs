package com.personal.ytmrs

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.media3.common.Player

private const val PREVIOUS = "com.personal.ytmrs.widget.PREVIOUS"
private const val TOGGLE = "com.personal.ytmrs.widget.TOGGLE"
private const val NEXT = "com.personal.ytmrs.widget.NEXT"

/**
 * The home screen's widget. Its buttons act on the playback service's player while it is alive;
 * otherwise they open the app.
 */
class PlayerWidget : AppWidgetProvider() {
    companion object {
        /** The service's player, set while the service lives. */
        var player: Player? = null

        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))
            if (ids.isEmpty()) return
            val current = player
            val data = current?.currentMediaItem?.mediaMetadata
            val playing = current != null && current.playWhenReady && current.playbackState != Player.STATE_ENDED
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widget_title, data?.title ?: "ytm-rs")
            views.setTextViewText(R.id.widget_artist, data?.artist ?: "Toca para abrir")
            views.setImageViewResource(R.id.widget_toggle, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            val open = PendingIntent.getActivity(
                context,
                1,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_text, open)
            listOf(R.id.widget_previous to PREVIOUS, R.id.widget_toggle to TOGGLE, R.id.widget_next to NEXT).forEach { (view, action) ->
                val press = if (current?.currentMediaItem == null) {
                    open
                } else {
                    PendingIntent.getBroadcast(context, 0, Intent(context, PlayerWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                }
                views.setOnClickPendingIntent(view, press)
            }
            manager.updateAppWidget(ids, views)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action
        if (action != PREVIOUS && action != TOGGLE && action != NEXT) return
        val current = player
        if (current == null) {
            // The app was closed: the buttons are drawn again, now to open it.
            update(context)
            return
        }
        when (action) {
            PREVIOUS -> current.seekToPrevious()
            NEXT -> current.seekToNextMediaItem()
            else -> if (current.playWhenReady && current.playbackState != Player.STATE_ENDED) {
                current.pause()
            } else {
                if (current.playbackState == Player.STATE_ENDED) current.seekToDefaultPosition()
                current.prepare()
                current.play()
            }
        }
    }
}
