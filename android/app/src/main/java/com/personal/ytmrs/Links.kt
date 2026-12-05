package com.personal.ytmrs

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** What a YouTube or YouTube Music link points to. */
sealed interface YtLink {
    data class SongLink(val id: String) : YtLink
    data class ListLink(val id: String) : YtLink
    data class ArtistLink(val id: String) : YtLink
}

private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
private val PAGE_ID = Regex("[A-Za-z0-9_-]{2,80}")

/** The first YouTube link in [text] (what another app shares often has words around it). */
fun parseLink(text: String): YtLink? {
    val url = Regex("https?://\\S+").find(text)?.value ?: return null
    val uri = Uri.parse(url)
    val host = uri.host?.lowercase() ?: return null
    val path = uri.pathSegments
    fun song(id: String?) = id?.takeIf { VIDEO_ID.matches(it) }?.let { YtLink.SongLink(it) }
    if (host == "youtu.be") return song(path.firstOrNull())
    if (host != "youtube.com" && !host.endsWith(".youtube.com")) return null
    val second = path.getOrNull(1)?.takeIf { PAGE_ID.matches(it) }
    return when (path.firstOrNull()) {
        "watch" -> song(uri.getQueryParameter("v"))
        "shorts", "live" -> song(second)
        "playlist" -> uri.getQueryParameter("list")?.takeIf { PAGE_ID.matches(it) }?.let { YtLink.ListLink(it) }
        "browse" -> second?.let {
            when {
                it.startsWith("MPRE") -> YtLink.ListLink(it)
                it.startsWith("VL") -> YtLink.ListLink(it.removePrefix("VL"))
                it.startsWith("UC") -> YtLink.ArtistLink(it)
                else -> null
            }
        }
        "channel" -> second?.let { YtLink.ArtistLink(it) }
        else -> null
    }
}

/** Receives links opened or shared from other apps and hands them to the main screen. */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.dataString ?: intent?.getStringExtra(Intent.EXTRA_TEXT)
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.LINK, text.orEmpty())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
