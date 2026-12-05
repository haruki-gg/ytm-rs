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

/** A song that played, and when; [at] is 0 for those from before the history kept times. */
data class Played(val song: Song, val at: Long)

private const val HISTORY_LIMIT = 2000
/** The same song again within this is the same listen (paused and resumed). */
private const val SAME_LISTEN_MS = 30 * 60_000L

/** What is kept on this phone only: shortcuts, downloads, history and what not to recommend. */
object Store {
    private var prefs: SharedPreferences? = null
    var pins by mutableStateOf(emptyList<Song>())
        private set
    var downloads by mutableStateOf(emptyList<Song>())
        private set
    var savedLists by mutableStateOf(emptyList<SavedList>())
        private set
    /** The songs played lately, newest first: the seeds for "Porque escuchaste…". */
    var recent by mutableStateOf(emptyList<Song>())
        private set
    /** Everything played on this phone, newest first. */
    var history by mutableStateOf(emptyList<Played>())
        private set
    /** Songs liked from this app, newest first, until YouTube's own list shows them. */
    var likedLocal by mutableStateOf(emptyList<Song>())
        private set
    /** Songs whose like was removed here, hidden until YouTube's list stops showing them. */
    var unlikedLocal by mutableStateOf(emptySet<String>())
        private set
    /** The songs YouTube says are liked, as of the last time its list was read. */
    var likedIds by mutableStateOf(emptySet<String>())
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
        recent = songs(p.getString("recent", null))
        history = if (p.contains("history")) {
            runCatching {
                val a = JSONArray(p.getString("history", "[]"))
                List(a.length()) {
                    val o = a.getJSONObject(it)
                    Played(Song(o.getString("id"), o.getString("title"), o.getString("subtitle"), o.getString("thumbnail")), o.getLong("at"))
                }
            }.getOrDefault(emptyList())
        } else {
            recent.map { Played(it, 0L) }
        }
        likedLocal = songs(p.getString("likes", null))
        unlikedLocal = p.getStringSet("unliked", emptySet()).orEmpty().toSet()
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

    fun played(song: Song) {
        if (song.id.isEmpty()) return
        val clean = song.copy(setId = null)
        if (recent.firstOrNull()?.id != song.id) {
            recent = (listOf(clean) + recent.filter { it.id != song.id }).take(40)
            prefs?.edit()?.putString("recent", json(recent))?.apply()
        }
        val now = System.currentTimeMillis()
        val last = history.firstOrNull()
        if (last != null && last.song.id == song.id && now - last.at < SAME_LISTEN_MS) return
        history = (listOf(Played(clean, now)) + history).take(HISTORY_LIMIT)
        writeHistory()
    }

    private fun writeHistory() {
        val a = JSONArray(
            history.map {
                JSONObject().put("id", it.song.id).put("title", it.song.title).put("subtitle", it.song.subtitle)
                    .put("thumbnail", it.song.thumbnail).put("at", it.at)
            },
        )
        prefs?.edit()?.putString("history", a.toString())?.apply()
    }

    fun forgetPlayed(entry: Played) {
        history = history.filter { it !== entry }
        writeHistory()
        // Gone from the history altogether: it no longer seeds recommendations either.
        if (history.none { it.song.id == entry.song.id }) {
            recent = recent.filter { it.id != entry.song.id }
            prefs?.edit()?.putString("recent", json(recent))?.apply()
        }
    }

    fun clearHistory() {
        history = emptyList()
        recent = emptyList()
        writeHistory()
        prefs?.edit()?.remove("recent")?.apply()
    }

    /** A playlist that is a shortcut got a new name. */
    fun renamePin(id: String, title: String) {
        if (!pinned(id)) return
        pins = pins.map { if (it.id == id) it.copy(title = title) else it }
        prefs?.edit()?.putString("pins", json(pins))?.apply()
    }

    private fun writeLikes() {
        prefs?.edit()?.putString("likes", json(likedLocal))?.putStringSet("unliked", unlikedLocal)?.apply()
    }

    /** A like given or taken back here: "Música que te gustó" shows it at once. */
    fun setLiked(song: Song, liked: Boolean) {
        if (liked) {
            likedLocal = listOf(song.copy(setId = null)) + likedLocal.filter { it.id != song.id }
            unlikedLocal = unlikedLocal - song.id
            likedIds = likedIds + song.id
        } else {
            likedLocal = likedLocal.filter { it.id != song.id }
            unlikedLocal = unlikedLocal + song.id
            likedIds = likedIds - song.id
        }
        writeLikes()
    }

    fun isLiked(id: String) = id !in unlikedLocal && (id in likedIds || likedLocal.any { it.id == id })

    /** YouTube's list of liked songs was read: what it already shows no longer needs keeping here. */
    fun syncLikes(server: List<Song>) {
        val ids = server.map { it.id }.toSet()
        likedIds = ids
        likedLocal = likedLocal.filter { it.id !in ids }
        unlikedLocal = unlikedLocal.filter { it in ids }.toSet()
        writeLikes()
    }

    /** YouTube's liked songs, with the likes given here that it does not list yet. */
    fun likedView(server: List<Song>): List<Song> {
        val ids = server.map { it.id }.toSet()
        return likedLocal.filter { it.id !in ids && it.id !in unlikedLocal } + server.filter { it.id !in unlikedLocal }
    }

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
