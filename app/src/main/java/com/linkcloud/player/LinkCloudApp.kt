package com.linkcloud.player

import android.app.Application
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.player.PlayerEngine
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class LinkCloudApp : Application() {

    @Inject lateinit var playerEngine: PlayerEngine

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.write("app.log", "app start, version ${BuildConfig.VERSION_NAME}")
        // Loading LibVLC's plugins takes a moment: start it now, off the main
        // thread, so it is ready by the time the user presses Play.
        playerEngine.warmup()
    }
}
