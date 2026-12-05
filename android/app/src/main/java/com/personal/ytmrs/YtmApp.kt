package com.personal.ytmrs

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache

/** Started before any screen or service: what they all share is set up here. */
class YtmApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Net.init(this)
        Store.init(this)
        Loudness.init(this)
        Downloads.init(this)
    }

    /** Covers once seen are kept, so they show without a connection too. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .diskCache(DiskCache.Builder().directory(cacheDir.resolve("covers")).maxSizeBytes(100L * 1024 * 1024).build())
        .build()
}
