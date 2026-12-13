package com.linkcloud.player.player

import android.content.Context
import com.linkcloud.player.core.log.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.videolan.libvlc.LibVLC
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one LibVLC instance, shared by every player (port of PlayerEngine.cs).
 *
 * Creating it loads all of VLC's plugins, which takes a moment, so it is
 * started in the background when the app starts ([warmup]) and the player
 * waits on [get] if it isn't ready yet.
 */
@Singleton
class PlayerEngine @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var instance: Deferred<LibVLC>? = null
    @Volatile private var failed = false

    fun warmup() {
        start()
    }

    suspend fun get(): LibVLC = start().await()

    @Synchronized
    private fun start(): Deferred<LibVLC> {
        instance?.let { if (!failed) return it } // retry only if the last attempt failed
        failed = false
        return scope.async {
            try {
                create()
            } catch (e: Throwable) {
                failed = true
                AppLog.write("app.log", "LibVLC failed to start: $e")
                throw e
            }
        }.also { instance = it }
    }

    private fun create(): LibVLC {
        val started = System.nanoTime()
        val options = arrayListOf(
            "--no-video-title-show",
            // Keeps the voice at normal pitch when the playback speed changes.
            "--audio-time-stretch",
            // Warnings and errors to logcat (tag "VLC").
            "-v",
        )
        val libVlc = LibVLC(context, options)
        AppLog.write("app.log", "LibVLC ready in ${(System.nanoTime() - started) / 1_000_000} ms")
        return libVlc
    }

    // LibVLC 3.x for Android has no log callback (Windows writes vlc.log from
    // one); its messages go to logcat. Revisit if a later version adds one.
}
