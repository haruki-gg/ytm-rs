package com.personal.ytmrs

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val ROOT = "root"
private const val DOWNLOADED = "downloaded"
private const val RECENT = "recent"
private const val MINE = "playlists"
private const val LIST = "list:"
private const val SAVED = "saved:"

/** Only these may look through the library: any app can connect to the playback service. */
private val BROWSERS = setOf(
    "com.google.android.projection.gearhead",
    "com.google.android.autosimulator",
    "com.android.car.media",
)

/** What Android Auto shows to pick music from, and how what is picked reaches the player. */
@OptIn(UnstableApi::class)
class AutoLibrary(private val context: Context) : MediaLibrarySession.Callback {
    private val worker = Executors.newSingleThreadExecutor()
    /** Songs shown to the car, and the list each was last shown in. */
    private val shown = ConcurrentHashMap<String, List<Song>>()

    private fun folder(id: String, title: String, art: String = ""): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setArtworkUri(if (art.isEmpty()) null else Uri.parse(art)).build(),
        )
        .build()

    private fun songs(list: List<Song>): List<MediaItem> = list.map { song ->
        shown[song.id] = list
        val item = song.toMediaItem()
        item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setIsBrowsable(false).setIsPlayable(true).build())
            .build()
    }

    private fun children(parent: String): List<MediaItem> = when {
        parent == ROOT -> listOf(folder(DOWNLOADED, "Descargas"), folder(RECENT, "Recientes"), folder(MINE, "Playlists"))
        parent == DOWNLOADED -> Store.savedLists.map { folder(SAVED + it.list.id, it.list.title, it.list.thumbnail) } + songs(Store.downloads)
        parent == RECENT -> songs(Store.recent)
        parent == MINE ->
            if (!Account.signedIn()) emptyList()
            else listOf(folder(LIST + "LM", "Canciones que te gustan")) +
                Core.account().filter { it.id != "LM" }.map { folder(LIST + it.id, it.title, it.thumbnail) }
        parent.startsWith(SAVED) -> songs(Store.savedLists.firstOrNull { it.list.id == parent.removePrefix(SAVED) }?.songs.orEmpty())
        parent.startsWith(LIST) -> songs(Core.account(parent.removePrefix(LIST)).take(200))
        else -> emptyList()
    }

    override fun onGetLibraryRoot(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "ytm-rs"), params))

    override fun onGetChildren(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val allowed = browser.packageName == context.packageName || browser.packageName in BROWSERS
        return Futures.submit(
            Callable {
                val all = if (allowed) runCatching { children(parentId) }.getOrDefault(emptyList()) else emptyList()
                val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
                val to = (from.toLong() + pageSize).coerceAtMost(all.size.toLong()).toInt()
                LibraryResult.ofItemList(all.subList(from, to), params)
            },
            worker,
        )
    }

    override fun onGetItem(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val song = shown[mediaId]?.firstOrNull { it.id == mediaId }
        val item = if (song != null) songs(listOf(song)).first() else folder(mediaId, "ytm-rs")
        return Futures.immediateFuture(LibraryResult.ofItem(item, null))
    }

    /** A controller's items arrive without their address, and the car's without their names. */
    private fun filled(item: MediaItem): MediaItem {
        val known = if (item.mediaMetadata.title == null) shown[item.mediaId]?.firstOrNull { it.id == item.mediaId } else null
        val full = known?.toMediaItem() ?: item
        return full.buildUpon().setUri("ytm://track/${full.mediaId}").build()
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        // "Play …" said to the car: the words are looked up.
        val words = mediaItems.singleOrNull()?.requestMetadata?.searchQuery
        if (words != null) {
            return Futures.submit(
                Callable { Core.songs(words).take(20).map { filled(it.toMediaItem()) }.toMutableList() },
                worker,
            )
        }
        return Futures.immediateFuture(mediaItems.map { filled(it) }.toMutableList())
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val one = mediaItems.singleOrNull()
        // A song picked in the car, which sends only its id: the list it was in plays from it.
        if (one != null && one.mediaMetadata.title == null) {
            val list = shown[one.mediaId]
            val at = list?.indexOfFirst { it.id == one.mediaId } ?: -1
            if (list != null && at >= 0) {
                Autoplay.stop()
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(list.map { filled(it.toMediaItem()) }, at, startPositionMs),
                )
            }
        }
        return Futures.transform(
            onAddMediaItems(mediaSession, controller, mediaItems),
            { items -> MediaSession.MediaItemsWithStartPosition(items!!, startIndex, startPositionMs) },
            worker,
        )
    }

    /** Play pressed on headphones or a car with the app closed: the queue as it was left. */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val saved = QueueMemory.load(context) ?: return Futures.immediateFailedFuture(UnsupportedOperationException())
        return Futures.immediateFuture(saved)
    }

    fun release() {
        worker.shutdown()
    }
}
