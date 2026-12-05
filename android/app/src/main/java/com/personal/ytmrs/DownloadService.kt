package com.personal.ytmrs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

private const val CHANNEL = "downloads"
private const val NOTIFICATION = 7

/**
 * Keeps the app alive, with a notification, while [Downloads] has work: leaving the app or
 * locking the phone no longer cuts a long download. It ends by itself when there is none.
 */
class DownloadService : Service() {
    companion object {
        fun start(context: Context) {
            // Refused when the app is in the background: the download goes on without it.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lock: PowerManager.WakeLock? = null
    private val watch = object : Runnable {
        override fun run() {
            if (!Downloads.busy()) {
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
            handler.postDelayed(this, 1_000)
        }
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_music)
        .setContentTitle("Descargando música")
        .setContentText(Downloads.summary())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION, notification(), type) }.onFailure { stopSelf() }
        if (lock == null) {
            // The screen being off must not stop the processor. An hour at most.
            lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytm:downloads")
                .apply { acquire(60 * 60 * 1000L) }
        }
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 1_000)
        return START_NOT_STICKY
    }

    /** Android 15 limits how long this kind of service may run. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        super.onDestroy()
    }
}
