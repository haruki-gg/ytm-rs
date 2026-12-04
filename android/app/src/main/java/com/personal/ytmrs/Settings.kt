package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences

/** Choices shared by the screen and the playback service, which run in one process. */
object Settings {
    const val MIX = "mix_audio"

    fun of(context: Context): SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
