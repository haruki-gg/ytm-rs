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

data class Artist(
    val name: String,
    val listeners: String,
    val thumbnail: String,
    val songs: List<Song>,
    val allSongs: String?,
    val sections: List<Section>,
    /** What following them needs; null when YouTube offers no such button. */
    val channelId: String?,
    val subscribed: Boolean,
)

/** A playlist's or album's songs; [owned] when it can be edited, [saveId] is what saving it needs. */
data class PageInfo(val songs: List<Song>, val owned: Boolean, val saveId: String?, val title: String = "", val thumbnail: String = "")

/** An artist's or album's page. */
data class Link(val id: String, val name: String)

data class SongInfo(val mix: List<Song>, val artist: Link?, val album: Link?, val saveToken: String?, val unsaveToken: String?, val own: Song? = null)

data class StreamInfo(val url: String, val size: Long, val userAgent: String, val loudness: Float? = null)

/** One of the person's Spotify lists: Liked Songs when [liked], else a playlist. [count] is -1 when unknown. */
data class SpotifyEntry(val id: String, val name: String, val owner: String, val count: Int, val liked: Boolean)

data class SpotifyAccount(val name: String, val library: List<SpotifyEntry>)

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
            if (a.isNull("channelId")) null else a.getString("channelId"),
            a.optBoolean("subscribed"),
        )
    }

    /** One playlist or album, with what can be done with it. */
    fun page(id: String): PageInfo {
        val a = signed(JSONObject().put("id", id))
        return PageInfo(parse(a.getJSONArray("items")), a.optBoolean("owned"), if (a.isNull("saveId")) null else a.getString("saveId"), a.optString("title"), a.optString("thumbnail"))
    }

    /** Albums for the words typed, or with [albums] false, playlists. */
    fun find(words: String, albums: Boolean): List<Song> {
        return parse(unwrap(library(JSONObject().put("find", words).put("albums", albums).toString())).getJSONArray("ok"))
    }

    fun savedAlbums(): List<Song> = parse(signed(JSONObject().put("library", "albums")).getJSONArray("items"))

    fun savedArtists(): List<Song> = parse(signed(JSONObject().put("library", "artists")).getJSONArray("items"))

    /** The account's own playlists: those songs can be added to. All of them if YouTube does not say. */
    fun ownPlaylists(): List<Song> {
        val items = signed(JSONObject().put("library", "playlists")).getJSONArray("items")
        val all = parse(items)
        val own = all.filterIndexed { i, _ -> items.getJSONObject(i).optBoolean("editable") }
        return own.ifEmpty { all }.filter { it.id != "LM" && it.id != "SE" }
    }

    /** Puts a played song in the account's YouTube history. */
    fun reportPlay(id: String) {
        signed(JSONObject().put("report", id))
    }

    /** What a song's "Related" tab shows. */
    fun related(id: String): List<Section> = sections(signed(JSONObject().put("related", id)).getJSONArray("sections"))

    /** New releases and charts. */
    fun explore(): List<Section> = sections(signed(JSONObject().put("explore", true)).getJSONArray("sections"))

    /** What the account played lately on YouTube Music. */
    fun accountHistory(): List<Song> = parse(signed(JSONObject().put("history", true)).getJSONArray("items"))

    private fun signed(request: JSONObject): JSONObject {
        val answer = unwrap(library(request.put("cookie", Account.cookie() ?: "").toString())).getJSONObject("ok")
        Account.keep(answer.getJSONArray("cookies"))
        return answer
    }

    fun songInfo(id: String): SongInfo {
        val a = signed(JSONObject().put("song", id))
        fun link(key: String) = a.optJSONObject(key)?.let { Link(it.getString("id"), it.getString("name")) }
        return SongInfo(parse(a.getJSONArray("mix")), link("artist"), link("album"), if (a.isNull("save")) null else a.getString("save"), if (a.isNull("unsave")) null else a.getString("unsave"), a.optJSONObject("own")?.let { parse(org.json.JSONArray().put(it)).first() })
    }

    /**
     * `like`, `unlike`, `save`/`unsave` (with the library token), `add` (with a playlist's id) or `remove` (with its id and [setId]).
     * With a list's id: `saveList`, `unsaveList`, `rename` (to [target]), `privacy` (to [target]) or `delete`.
     * With an artist's channel id: `follow` or `unfollow`.
     */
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

    // ---------------------------------------------------------------- Spotify, as its web player reads it

    private external fun spotify(request: String): String

    /** [spDc] is the cookie of a signed-in Spotify session, or null to read public playlists only. */
    private fun spotifyCall(op: String, spDc: String?, dir: String, extra: JSONObject.() -> Unit = {}): JSONObject {
        val request = JSONObject().put("op", op).put("dir", dir)
        if (spDc != null) request.put("sp_dc", spDc)
        request.extra()
        return unwrap(spotify(request.toString())).getJSONObject("ok")
    }

    private fun source(a: JSONObject, favorites: Boolean = false): Source {
        val t = a.getJSONArray("tracks")
        return Source(a.getString("name"), List(t.length()) { Track(t.getJSONObject(it).getString("title"), t.getJSONObject(it).getString("artist")) }, favorites)
    }

    fun spotifyAccount(spDc: String, dir: String): SpotifyAccount {
        val a = spotifyCall("account", spDc, dir)
        val lib = a.getJSONArray("library")
        return SpotifyAccount(
            a.optString("name"),
            List(lib.length()) {
                val o = lib.getJSONObject(it)
                SpotifyEntry(o.getString("id"), o.getString("name"), o.optString("owner"), if (o.isNull("count")) -1 else o.getInt("count"), o.getBoolean("liked"))
            },
        )
    }

    fun spotifyLiked(spDc: String, dir: String): Source = source(spotifyCall("liked", spDc, dir), favorites = true)

    fun spotifyPlaylist(id: String, spDc: String?, dir: String): Source = source(spotifyCall("playlist", spDc, dir) { put("id", id) })

    fun spotifyLink(link: String, spDc: String?, dir: String): Source = source(spotifyCall("link", spDc, dir) { put("link", link) })

    /** [low] asks for the data saver's smaller stream. */
    fun resolve(videoId: String, low: Boolean = false): StreamInfo {
        val s = unwrap(stream(if (low) "low:$videoId" else videoId)).getJSONObject("ok")
        return StreamInfo(s.getString("url"), s.getLong("size"), s.getString("userAgent"), if (s.isNull("loudness")) null else s.getDouble("loudness").toFloat())
    }
}
