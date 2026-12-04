package com.personal.ytmrs

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException

/**
 * Spotify the way the desktop app does it: the person signs in on Spotify's own page (see
 * [SpotifyLoginActivity]) and the app keeps the `sp_dc` cookie that page sets. With it the Rust
 * core reads the library as the web player does. No developer app, no Client ID, no Premium.
 * The password is typed into Spotify's page and never read by the app.
 */
object SpotifyAuth {
    /** The start of the message the core gives when the saved sign-in no longer works. */
    private const val EXPIRED = "Tu sesión de Spotify"
    private val SITES = listOf("https://open.spotify.com", "https://accounts.spotify.com")

    private var prefs: SharedPreferences? = null
    private var dir = ""

    var connected by mutableStateOf(false)
        private set
    var userName by mutableStateOf<String?>(null)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("spotify", Context.MODE_PRIVATE)
        prefs = p
        dir = context.applicationContext.filesDir.absolutePath
        connected = p.getString("sp_dc", null) != null
        userName = p.getString("user", null)
        // An older version signed in with a developer app's tokens: nothing of that is kept.
        if (p.contains("refresh") || p.contains("client")) p.edit().clear().putString("sp_dc", p.getString("sp_dc", null)).apply()
    }

    /** The cookie Spotify's sign-in page set on open.spotify.com, if the person is signed in there. */
    fun webCookie(): String? = CookieManager.getInstance().getCookie(SITES[0])
        ?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("sp_dc=") }?.removePrefix("sp_dc=")?.ifEmpty { null }

    fun login(spDc: String) {
        prefs?.edit()?.putString("sp_dc", spDc)?.remove("user")?.apply()
        userName = null
        connected = true
    }

    fun logout() {
        prefs?.edit()?.remove("sp_dc")?.remove("user")?.apply()
        userName = null
        connected = false
        // So the next sign-in asks for the account again instead of reusing this one.
        Handler(Looper.getMainLooper()).post {
            val jar = CookieManager.getInstance()
            for (site in SITES) {
                jar.getCookie(site)?.split(";")?.map { it.trim().substringBefore("=") }?.filter { it.isNotEmpty() }?.forEach {
                    jar.setCookie(site, "$it=; Max-Age=0; Domain=.spotify.com; Path=/")
                    jar.setCookie(site, "$it=; Max-Age=0; Path=/")
                }
            }
            jar.flush()
        }
    }

    private fun session(): String = prefs?.getString("sp_dc", null) ?: throw IOException("$EXPIRED venció: vuelve a iniciar sesión")

    /** A call that signs the person out when Spotify says the saved session is over. */
    private fun <T> guarded(call: () -> T): T = try {
        call()
    } catch (e: IOException) {
        if (e.message?.startsWith(EXPIRED) == true) logout()
        throw e
    }

    /** The person's name and lists. Blocks: call it off the main thread. */
    fun account(): SpotifyAccount = guarded { Core.spotifyAccount(session(), dir) }.also { account ->
        if (account.name.isNotBlank()) {
            userName = account.name
            prefs?.edit()?.putString("user", account.name)?.apply()
        }
    }

    fun liked(): Source = guarded { Core.spotifyLiked(session(), dir) }

    fun playlist(id: String): Source = guarded { Core.spotifyPlaylist(id, session(), dir) }

    /** A playlist from its link: the whole list, public or the person's own. Blocks. */
    fun link(text: String): Source {
        val signedIn = prefs?.getString("sp_dc", null)
        return try {
            guarded { Core.spotifyLink(text, signedIn, dir) }
        } catch (e: IOException) {
            // A session that ended must not stop a public link from working.
            if (signedIn != null && e.message?.startsWith(EXPIRED) == true) Core.spotifyLink(text, null, dir) else throw e
        }
    }
}
