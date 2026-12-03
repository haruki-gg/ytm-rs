package com.personal.ytmrs

import org.json.JSONObject

data class Song(val id: String, val title: String, val subtitle: String, val thumbnail: String)

data class StreamInfo(val url: String, val size: Long, val userAgent: String)

/** The Rust library. Its calls block: never use them on the main thread. */
object Core {
    init {
        System.loadLibrary("ytmcore")
    }

    private external fun search(query: String): String
    private external fun stream(videoId: String): String

    private fun unwrap(json: String): JSONObject {
        val o = JSONObject(json)
        if (o.has("error")) throw java.io.IOException(o.getString("error"))
        return o
    }

    fun songs(query: String): List<Song> {
        val a = unwrap(search(query)).getJSONArray("ok")
        return (0 until a.length()).map {
            val s = a.getJSONObject(it)
            Song(s.getString("id"), s.getString("title"), s.getString("subtitle"), s.getString("thumbnail"))
        }
    }

    fun resolve(videoId: String): StreamInfo {
        val s = unwrap(stream(videoId)).getJSONObject("ok")
        return StreamInfo(s.getString("url"), s.getLong("size"), s.getString("userAgent"))
    }
}
