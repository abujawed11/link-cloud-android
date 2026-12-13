package com.linkcloud.player

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.player.PlayerEngine
import com.linkcloud.player.player.stream.StreamCacheFactory
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class LinkCloudApp : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var playerEngine: PlayerEngine
    @Inject lateinit var okHttp: OkHttpClient
    @Inject lateinit var streamCache: StreamCacheFactory

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.write("app.log", "app start, version ${BuildConfig.VERSION_NAME}")
        // Loading LibVLC's plugins takes a moment: start it now, off the main
        // thread, so it is ready by the time the user presses Play.
        playerEngine.warmup()
        // Chunk folders left by a session that was killed mid-playback.
        streamCache.cleanupStale()
    }

    /**
     * Coil loads thumbnails with the app's OkHttp client, so the login cookie
     * goes along. Thumbnail URLs carry `?v=<generated at>`, so Coil's disk
     * cache can keep them for good (a new thumbnail gets a new URL).
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { okHttp })) }
            .crossfade(true)
            .build()
}
