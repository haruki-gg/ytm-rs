package com.personal.ytmrs

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** One of the person's Spotify playlists; [readable] when Spotify lets the app read its songs. */
class SpotifyList(val id: String, val name: String, val total: Int, val readable: Boolean)

/**
 * Signing in to Spotify the official way (authorization code with PKCE, in the browser), to read
 * the person's favourite songs and playlists. It needs the Client ID of an app registered at
 * developer.spotify.com/dashboard, with [REDIRECT] as a redirect address.
 */
object SpotifyAuth {
    const val REDIRECT = "ytmrs://spotify-callback"

    /** Put the Client ID here to ship it with the app; blank asks for it on the screen. */
    private const val BUILT_IN_CLIENT_ID = ""
    private const val SCOPES = "user-library-read playlist-read-private playlist-read-collaborative"

    private var prefs: SharedPreferences? = null
    private var accessToken: String? = null
    private var expiresAt = 0L
    private var userId: String? = null

    val clientIdIsBuiltIn get() = BUILT_IN_CLIENT_ID.isNotEmpty()

    var clientId by mutableStateOf("")
        private set
    var connected by mutableStateOf(false)
        private set
    var userName by mutableStateOf<String?>(null)
        private set

    /** The code Spotify sent back, waiting to be exchanged for a session. */
    var pendingCode by mutableStateOf<String?>(null)

    /** Something to tell the person, like a sign-in that was cancelled. */
    var notice by mutableStateOf<String?>(null)

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("spotify", Context.MODE_PRIVATE)
        prefs = p
        clientId = BUILT_IN_CLIENT_ID.ifEmpty { p.getString("client", "").orEmpty() }
        connected = p.getString("refresh", null) != null
        userName = p.getString("user", null)
        userId = p.getString("userId", null)
    }

    fun saveClientId(id: String) {
        clientId = id.trim()
        prefs?.edit()?.putString("client", clientId)?.apply()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    /** Opens Spotify's sign-in page in the browser. */
    fun begin(context: Context) {
        val random = SecureRandom()
        val verifier = b64(ByteArray(64).also { random.nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = b64(ByteArray(16).also { random.nextBytes(it) })
        prefs?.edit()?.putString("verifier", verifier)?.putString("state", state)?.apply()
        notice = null
        val uri = Uri.Builder().scheme("https").authority("accounts.spotify.com").path("authorize")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Spotify sent the person back to the app. */
    fun onCallback(uri: Uri) {
        val error = uri.getQueryParameter("error")
        if (error != null) {
            notice = "Spotify no dio acceso ($error)"
            return
        }
        if (uri.getQueryParameter("state") != prefs?.getString("state", null)) {
            notice = "La respuesta de Spotify no corresponde a esta solicitud. Intenta de nuevo."
            return
        }
        pendingCode = uri.getQueryParameter("code")
    }

    /** Trades the code for a session. Blocks: call it off the main thread. */
    fun exchange(code: String) {
        val verifier = prefs?.getString("verifier", null) ?: throw IOException("Falta la verificación: vuelve a iniciar sesión")
        store(
            post(
                "grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT,
                "client_id" to clientId, "code_verifier" to verifier,
            ),
        )
        val me = api("/me")
        userId = me.optString("id")
        userName = me.optString("display_name").ifBlank { userId }
        prefs?.edit()?.putString("user", userName)?.putString("userId", userId)?.apply()
        connected = true
    }

    fun logout() {
        accessToken = null
        expiresAt = 0L
        userId = null
        userName = null
        connected = false
        prefs?.edit()?.remove("refresh")?.remove("user")?.remove("userId")?.apply()
    }

    private fun store(json: JSONObject) {
        accessToken = json.getString("access_token")
        expiresAt = System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 60) * 1000
        val refresh = json.optString("refresh_token")
        if (refresh.isNotEmpty()) prefs?.edit()?.putString("refresh", refresh)?.apply()
    }

    private fun token(): String {
        val current = accessToken
        if (current != null && System.currentTimeMillis() < expiresAt) return current
        val refresh = prefs?.getString("refresh", null) ?: throw IOException("Inicia sesión en Spotify")
        try {
            store(post("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to clientId))
        } catch (e: IOException) {
            logout()
            throw IOException("La sesión de Spotify venció: inicia sesión de nuevo")
        }
        return accessToken ?: throw IOException("Inicia sesión en Spotify")
    }

    private fun errorText(c: HttpURLConnection): String {
        val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        val json = runCatching { JSONObject(body) }.getOrNull()
        val inner = json?.optJSONObject("error")?.optString("message")
        return (inner ?: json?.optString("error_description")).orEmpty().ifBlank { "código ${c.responseCode}" }
    }

    private fun post(vararg params: Pair<String, String>): JSONObject {
        val body = params.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
        val c = URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode !in 200..299) throw IOException("Spotify respondió: ${errorText(c)}")
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    /** A Spotify Web API request, by path or by the full address of a next page. Blocks. */
    private fun api(pathOrUrl: String): JSONObject {
        var renewed = false
        var waits = 0
        while (true) {
            val c = URL(if (pathOrUrl.startsWith("http")) pathOrUrl else "https://api.spotify.com/v1$pathOrUrl").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("Authorization", "Bearer ${token()}")
                val code = c.responseCode
                when {
                    code in 200..299 -> return JSONObject(c.inputStream.bufferedReader().readText())
                    code == 401 && !renewed -> {
                        renewed = true
                        expiresAt = 0L
                    }
                    code == 429 && waits < 4 -> {
                        waits++
                        val seconds = c.getHeaderField("Retry-After")?.toLongOrNull() ?: 2L
                        Thread.sleep(seconds.coerceIn(1L, 30L) * 1000)
                    }
                    code == 403 || code == 404 -> throw IOException("Spotify no dio acceso: ${errorText(c)}")
                    else -> throw IOException("Spotify respondió: ${errorText(c)}")
                }
            } finally {
                c.disconnect()
            }
        }
    }

    private fun nextPage(page: JSONObject): String? = if (page.isNull("next")) null else page.getString("next").ifEmpty { null }

    private fun track(o: JSONObject?): Track? {
        if (o == null || o.optString("type", "track") != "track") return null
        val name = o.optString("name").trim()
        if (name.isEmpty()) return null
        val artists = o.optJSONArray("artists")
        val names = (0 until (artists?.length() ?: 0)).map { artists!!.getJSONObject(it).optString("name") }.filter { it.isNotEmpty() }
        return Track(name, names.joinToString(", "))
    }

    /** How many favourite songs the person has. */
    fun savedTotal(): Int = api("/me/tracks?limit=1").optInt("total")

    fun savedTracks(): List<Track> {
        val out = mutableListOf<Track>()
        var url: String? = "/me/tracks?limit=50"
        while (url != null) {
            val page = api(url)
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) track(items.getJSONObject(i).optJSONObject("track"))?.let { out += it }
            url = nextPage(page)
        }
        return out
    }

    fun playlists(): List<SpotifyList> {
        val out = mutableListOf<SpotifyList>()
        var url: String? = "/me/playlists?limit=50"
        while (url != null) {
            val page = api(url)
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) {
                val p = items.optJSONObject(i) ?: continue
                val total = p.optJSONObject("items")?.optInt("total") ?: p.optJSONObject("tracks")?.optInt("total") ?: 0
                // Spotify only gives the songs of the person's own playlists, or shared ones.
                val mine = p.optJSONObject("owner")?.optString("id") == userId || p.optBoolean("collaborative")
                out += SpotifyList(p.getString("id"), p.optString("name").ifBlank { "Playlist de Spotify" }, total, mine)
            }
            url = nextPage(page)
        }
        return out
    }

    fun playlistTracks(id: String): List<Track> {
        val out = mutableListOf<Track>()
        var url: String? = "/playlists/$id/items?limit=50"
        while (url != null) {
            val page = api(url)
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) {
                val entry = items.getJSONObject(i)
                track(entry.optJSONObject("item") ?: entry.optJSONObject("track"))?.let { out += it }
            }
            url = nextPage(page)
        }
        return out
    }
}
