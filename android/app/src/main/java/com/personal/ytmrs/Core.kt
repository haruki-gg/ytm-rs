package com.personal.ytmrs

import org.json.JSONObject

data class Song(val id: String, val title: String, val subtitle: String, val thumbnail: String)

data class Chip(val title: String, val params: String)

/** A recommendation: a song, or with [isList] a playlist or album. */
data class Item(val song: Song, val isList: Boolean)

data class Section(val title: String, val rows: Boolean, val items: List<Item>)

data class HomePage(val chips: List<Chip>, val sections: List<Section>)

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

    /** The recommendations, filtered by a mood chip's [params] when given. */
    fun home(params: String?): HomePage {
        val request = JSONObject().put("cookie", Account.cookie() ?: "").put("home", true)
        if (params != null) request.put("params", params)
        val answer = unwrap(library(request.toString())).getJSONObject("ok")
        Account.keep(answer.getJSONArray("cookies"))
        val chips = answer.getJSONArray("chips")
        val sections = answer.getJSONArray("sections")
        return HomePage(
            (0 until chips.length()).map { chips.getJSONObject(it).run { Chip(getString("title"), getString("params")) } },
            (0 until sections.length()).map {
                val s = sections.getJSONObject(it)
                val items = s.getJSONArray("items")
                val songs = parse(items)
                Section(s.getString("title"), s.getBoolean("rows"), songs.mapIndexed { i, song -> Item(song, items.getJSONObject(i).getString("kind") == "list") })
            },
        )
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
