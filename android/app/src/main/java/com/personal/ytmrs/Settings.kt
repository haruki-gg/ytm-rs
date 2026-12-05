package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Choices shared by the screen and the playback service, which run in one process. */
object Settings {
    const val FOCUS = "pause_for_others"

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

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs = p
        pauseForOthers = p.getBoolean(FOCUS, true)
        dataSaver = p.getBoolean("data_saver", false)
        wifiOnly = p.getBoolean("wifi_only", false)
        reportHistory = p.getBoolean("report_history", false)
        cacheMb = p.getInt("cache_mb", 300)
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

    fun chooseCache(mb: Int) {
        cacheMb = mb
        prefs?.edit()?.putInt("cache_mb", mb)?.apply()
    }
}
