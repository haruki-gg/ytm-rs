package com.personal.ytmrs

import org.json.JSONObject

/** [setId] is this song's place in a playlist the account can edit. */
data class Song(val id: String, val title: String, val subtitle: String, val thumbnail: String, val setId: String? = null)

data class Chip(val title: String, val params: String)

/** A recommendation: a song, or with [isList] a playlist or album. */
data class Item(val song: Song, val isList: Boolean)

data class Section(val title: String, val rows: Boolean, val items: List<Item>)

data class HomePage(val chips: List<Chip>, val sections: List<Section>)

/** What the search box shows for the words typed so far. */
data class Results(val suggestions: List<String>, val artists: List<Song>, val songs: List<Song>)

data class Artist(val name: String, val listeners: String, val thumbnail: String, val songs: List<Song>, val allSongs: String?, val sections: List<Section>)

/** An artist's or album's page. */
data class Link(val id: String, val name: String)

data class SongInfo(val mix: List<Song>, val artist: Link?, val album: Link?, val saveToken: String?, val unsaveToken: String?)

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
        return HomePage(
            (0 until chips.length()).map { chips.getJSONObject(it).run { Chip(getString("title"), getString("params")) } },
            sections(answer.getJSONArray("sections")),
        )
    }

    fun live(query: String): Results {
        val answer = unwrap(library(JSONObject().put("live", query).toString())).getJSONObject("ok")
        val words = answer.getJSONArray("suggestions")
        return Results(List(words.length()) { words.getString(it) }, parse(answer.getJSONArray("artists")), parse(answer.getJSONArray("songs")))
    }

    fun artist(id: String): Artist {
        val request = JSONObject().put("cookie", Account.cookie() ?: "").put("artist", id)
        val a = unwrap(library(request.toString())).getJSONObject("ok")
        Account.keep(a.getJSONArray("cookies"))
        return Artist(
            a.getString("name"),
            a.getString("listeners"),
            a.getString("thumbnail"),
            parse(a.getJSONArray("songs")),
            if (a.isNull("allSongs")) null else a.getString("allSongs"),
            sections(a.getJSONArray("sections")),
        )
    }

    private fun signed(request: JSONObject): JSONObject {
        val answer = unwrap(library(request.put("cookie", Account.cookie() ?: "").toString())).getJSONObject("ok")
        Account.keep(answer.getJSONArray("cookies"))
        return answer
    }

    fun songInfo(id: String): SongInfo {
        val a = signed(JSONObject().put("song", id))
        fun link(key: String) = a.optJSONObject(key)?.let { Link(it.getString("id"), it.getString("name")) }
        return SongInfo(parse(a.getJSONArray("mix")), link("artist"), link("album"), if (a.isNull("save")) null else a.getString("save"), if (a.isNull("unsave")) null else a.getString("unsave"))
    }

    /** `like`, `unlike`, `save`/`unsave` (with the library token), `add` (with a playlist's id) or `remove` (with its id and [setId]). */
    fun change(kind: String, id: String, target: String = "", setId: String = "") {
        signed(JSONObject().put("song", id).put("change", kind).put("target", target).put("setId", setId))
    }

    /** A new private playlist of the account with these videos; returns its id. */
    fun createPlaylist(title: String, ids: List<String>): String {
        return signed(JSONObject().put("create", title).put("ids", org.json.JSONArray(ids))).getString("playlistId")
    }

    private fun sections(a: org.json.JSONArray): List<Section> = List(a.length()) { n ->
        val s = a.getJSONObject(n)
        val items = s.getJSONArray("items")
        val songs = parse(items)
        Section(s.getString("title"), s.getBoolean("rows"), songs.mapIndexed { i, song -> Item(song, items.getJSONObject(i).getString("kind") == "list") })
    }

    private fun parse(a: org.json.JSONArray): List<Song> {
        return (0 until a.length()).map {
            val s = a.getJSONObject(it)
            Song(s.getString("id"), s.getString("title"), s.getString("subtitle"), s.getString("thumbnail"), if (s.isNull("setId")) null else s.getString("setId"))
        }
    }

    fun resolve(videoId: String): StreamInfo {
        val s = unwrap(stream(videoId)).getJSONObject("ok")
        return StreamInfo(s.getString("url"), s.getLong("size"), s.getString("userAgent"))
    }
}
