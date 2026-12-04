package com.personal.ytmrs

import android.webkit.CookieManager
import android.webkit.WebStorage
import org.json.JSONArray

/**
 * The Google session is the sign-in page's cookies, which stay in this app's private
 * storage. The password is typed into Google's own page and never read by the app.
 */
object Account {
    private const val SITE = "https://music.youtube.com"

    fun cookie(): String? = CookieManager.getInstance().getCookie(SITE)

    fun signedIn(): Boolean = cookie()?.split(";")?.any { it.trim().startsWith("SAPISID=") } == true

    /** Takes the cookies Google replaced while the core used the session. */
    fun keep(lines: JSONArray) {
        if (lines.length() == 0 || !signedIn()) return
        val jar = CookieManager.getInstance()
        for (i in 0 until lines.length()) jar.setCookie(SITE, lines.getString(i))
        jar.flush()
    }

    fun signOut(done: () -> Unit) {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            done()
        }
    }
}
