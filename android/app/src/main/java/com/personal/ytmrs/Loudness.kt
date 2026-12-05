package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.pow

/** How loud YouTube says each song is, kept to even them out also without a connection. */
object Loudness {
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) prefs = context.applicationContext.getSharedPreferences("loudness", Context.MODE_PRIVATE)
    }

    /** [db] is how far above YouTube's usual level the song is. */
    fun remember(id: String, db: Float?) {
        if (db != null) prefs?.edit()?.putFloat(id, db)?.apply()
    }

    /** The volume that brings the song to the usual level. Loud ones are turned down; none is turned up. */
    fun gain(id: String): Float {
        val db = prefs?.getFloat(id, 0f) ?: 0f
        return if (db > 0f) 10f.pow(-db / 20f).coerceIn(0.2f, 1f) else 1f
    }
}
