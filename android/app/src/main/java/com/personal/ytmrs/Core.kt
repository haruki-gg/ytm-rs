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
    private external fun library(request: String): String

    private fun unwrap(json: String): JSONObject {
        val o = JSONObject(json)
        if (o.has("error")) throw java.io.IOException(o.getString("error"))
        return o
    }

    fun songs(query: String): List<Song> {
        return parse(unwrap(search(query)).getJSONArray("ok"))
    }

    /** The account's playlists, or with [id] one playlist's songs. */
    fun account(id: String? = null): List<Song> {
        val request = JSONObject().put("cookie", Account.cookie() ?: "")
        if (id != null) request.put("id", id)
        val answer = unwrap(library(request.toString())).getJSONObject("ok")
        Account.keep(answer.getJSONArray("cookies"))
        return parse(answer.getJSONArray("items"))
    }

    private fun parse(a: org.json.JSONArray): List<Song> {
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
