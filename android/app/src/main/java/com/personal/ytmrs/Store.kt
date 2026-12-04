package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** The main artist of a row whose second line reads "Artists • Album • 3:22". */
fun Song.artistName() = subtitle.substringBefore(" • ").trim()

/** A playlist or album rather than a song: video IDs are always 11 characters long. */
fun Song.isList() = id.length != 11

/** A playlist downloaded to this phone, with the songs that made it. */
data class SavedList(val list: Song, val songs: List<Song>)

/** What is kept on this phone only: shortcuts, downloads and what not to recommend. */
object Store {
    private var prefs: SharedPreferences? = null
    var pins by mutableStateOf(emptyList<Song>())
        private set
    var downloads by mutableStateOf(emptyList<Song>())
        private set
    var savedLists by mutableStateOf(emptyList<SavedList>())
        private set
    var hiddenSongs by mutableStateOf(emptySet<String>())
        private set
    var hiddenArtists by mutableStateOf(emptySet<String>())
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("mine", Context.MODE_PRIVATE)
        prefs = p
        pins = songs(p.getString("pins", null))
        downloads = songs(p.getString("downloads", null))
        savedLists = runCatching {
            val a = JSONArray(p.getString("lists", "[]"))
            List(a.length()) {
                val o = a.getJSONObject(it)
                SavedList(
                    Song(o.getString("id"), o.getString("title"), o.getString("subtitle"), o.getString("thumbnail")),
                    songs(o.getJSONArray("songs").toString()),
                )
            }
        }.getOrDefault(emptyList())
        hiddenSongs = p.getStringSet("hiddenSongs", emptySet()).orEmpty().toSet()
        hiddenArtists = p.getStringSet("hiddenArtists", emptySet()).orEmpty().toSet()
    }

    private fun songs(json: String?): List<Song> = runCatching {
        val a = JSONArray(json ?: "[]")
        List(a.length()) {
            val s = a.getJSONObject(it)
            Song(s.getString("id"), s.getString("title"), s.getString("subtitle"), s.getString("thumbnail"))
        }
    }.getOrDefault(emptyList())

    private fun json(songs: List<Song>) = JSONArray(
        songs.map { JSONObject().put("id", it.id).put("title", it.title).put("subtitle", it.subtitle).put("thumbnail", it.thumbnail) },
    ).toString()

    fun pinned(id: String) = pins.any { it.id == id }

    fun togglePin(song: Song) {
        pins = if (pinned(song.id)) pins.filter { it.id != song.id } else listOf(song) + pins
        prefs?.edit()?.putString("pins", json(pins))?.apply()
    }

    fun setDownload(song: Song, kept: Boolean) {
        downloads = downloads.filter { it.id != song.id }.let { if (kept) listOf(song) + it else it }
        prefs?.edit()?.putString("downloads", json(downloads))?.apply()
    }

    private fun writeLists() {
        val a = JSONArray(
            savedLists.map {
                JSONObject().put("id", it.list.id).put("title", it.list.title).put("subtitle", it.list.subtitle)
                    .put("thumbnail", it.list.thumbnail).put("songs", JSONArray(json(it.songs)))
            },
        )
        prefs?.edit()?.putString("lists", a.toString())?.apply()
    }

    fun saveList(list: Song, songs: List<Song>) {
        savedLists = listOf(SavedList(list, songs)) + savedLists.filter { it.list.id != list.id }
        writeLists()
    }

    fun dropList(id: String) {
        savedLists = savedLists.filter { it.list.id != id }
        writeLists()
    }

    /** Whether a downloaded song is still wanted: downloaded on its own, or in a downloaded playlist. */
    fun keeps(id: String) = downloads.any { it.id == id } || savedLists.any { l -> l.songs.any { it.id == id } }

    fun hideSong(id: String) {
        hiddenSongs = hiddenSongs + id
        prefs?.edit()?.putStringSet("hiddenSongs", hiddenSongs)?.apply()
    }

    fun hideArtist(name: String) {
        hiddenArtists = hiddenArtists + name
        prefs?.edit()?.putStringSet("hiddenArtists", hiddenArtists)?.apply()
    }

    fun showAll() {
        hiddenSongs = emptySet()
        hiddenArtists = emptySet()
        prefs?.edit()?.remove("hiddenSongs")?.remove("hiddenArtists")?.apply()
    }

    fun recommended(song: Song) = song.id !in hiddenSongs && song.artistName() !in hiddenArtists
}
