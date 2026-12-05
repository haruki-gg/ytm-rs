package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Choices shared by the screen and the playback service, which run in one process. */
object Settings {
    const val FOCUS = "pause_for_others"
    const val SPEED = "speed"

    private var prefs: SharedPreferences? = null

    /** Pause for calls and other apps' sound, as music apps usually do. */
    var pauseForOthers by mutableStateOf(true)
        private set
    var dataSaver by mutableStateOf(false)
        private set
    var wifiOnly by mutableStateOf(false)
        private set
    /** Send what is played to the account's YouTube history. Off unless asked for. */
    var reportHistory by mutableStateOf(false)
        private set
    var cacheMb by mutableIntStateOf(300)
        private set
    /** Even out how loud the songs are. */
    var normalize by mutableStateOf(false)
        private set
    /** Seconds two songs overlap; 0 without crossfade. */
    var crossfade by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    /** Keep the liked songs downloaded. */
    var autoLiked by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs = p
        pauseForOthers = p.getBoolean(FOCUS, true)
        dataSaver = p.getBoolean("data_saver", false)
        wifiOnly = p.getBoolean("wifi_only", false)
        reportHistory = p.getBoolean("report_history", false)
        cacheMb = p.getInt("cache_mb", 300)
        normalize = p.getBoolean("normalize", false)
        crossfade = p.getInt("crossfade", 0)
        speed = p.getFloat(SPEED, 1f)
        autoLiked = p.getBoolean("auto_liked", false)
    }

    fun listen(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs?.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unlisten(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs?.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun choosePause(on: Boolean) {
        pauseForOthers = on
        prefs?.edit()?.putBoolean(FOCUS, on)?.apply()
    }

    fun chooseDataSaver(on: Boolean) {
        dataSaver = on
        prefs?.edit()?.putBoolean("data_saver", on)?.apply()
    }

    fun chooseWifiOnly(on: Boolean) {
        wifiOnly = on
        prefs?.edit()?.putBoolean("wifi_only", on)?.apply()
    }

    fun chooseReportHistory(on: Boolean) {
        reportHistory = on
        prefs?.edit()?.putBoolean("report_history", on)?.apply()
    }

    fun chooseNormalize(on: Boolean) {
        normalize = on
        prefs?.edit()?.putBoolean("normalize", on)?.apply()
    }

    fun chooseCrossfade(seconds: Int) {
        crossfade = seconds
        prefs?.edit()?.putInt("crossfade", seconds)?.apply()
    }

    fun chooseSpeed(value: Float) {
        speed = value
        prefs?.edit()?.putFloat(SPEED, value)?.apply()
    }

    fun chooseAutoLiked(on: Boolean) {
        autoLiked = on
        prefs?.edit()?.putBoolean("auto_liked", on)?.apply()
    }

    fun chooseCache(mb: Int) {
        cacheMb = mb
        prefs?.edit()?.putInt("cache_mb", mb)?.apply()
    }
}
