package com.linkcloud.player.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.linkcloud.player.core.log.AppLog

/**
 * How the player fits in with the rest of the phone (PLAN.md 5.7), for as
 * long as the player screen is open:
 *
 * - a media session: headset and Bluetooth buttons (play/pause, and skip
 *   ±10 s for next/previous), and the title + thumbnail on car and
 *   Bluetooth displays;
 * - audio focus: another app's audio or a phone call pauses the video (a
 *   short interruption resumes it afterwards); notifications only duck it,
 *   which Android does by itself;
 * - "becoming noisy": unplugging headphones or disconnecting Bluetooth
 *   pauses at once, before the sound comes out of the speaker.
 *
 * No foreground service and no notification: leaving the app pauses
 * playback (decided 2026-12-13), so there's nothing to keep running.
 */
@MainThread
class MediaIntegration(private val context: Context, private val listener: Listener) : AutoCloseable {

    interface Listener {
        fun onPlayRequested()
        fun onPauseRequested()
        fun onSeekRequested(ms: Long)
        fun onSkipRequested(deltaMs: Long)
        /** Audio focus lost; [transient] = a short interruption (a call, a navigation prompt). */
        fun onFocusLost(transient: Boolean)
        fun onFocusRegained()
        /** Headphones unplugged / Bluetooth audio disconnected. */
        fun onBecomingNoisy()
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private var hasFocus = false

    private val session = MediaSession(context, "LinkCloudPlayer").apply {
        setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = listener.onPlayRequested()
                override fun onPause() = listener.onPauseRequested()
                override fun onStop() = listener.onPauseRequested()
                override fun onSeekTo(pos: Long) = listener.onSeekRequested(pos)
                override fun onFastForward() = listener.onSkipRequested(SKIP_MS)
                override fun onRewind() = listener.onSkipRequested(-SKIP_MS)
                override fun onSkipToNext() = listener.onSkipRequested(SKIP_MS)
                override fun onSkipToPrevious() = listener.onSkipRequested(-SKIP_MS)
            },
            handler,
        )
        isActive = true
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build(),
        )
        .setWillPauseWhenDucked(false) // notifications: let Android lower the volume
        .setOnAudioFocusChangeListener({ change ->
            if (closed) return@setOnAudioFocusChangeListener
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasFocus = false
                    listener.onFocusLost(transient = false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> listener.onFocusLost(transient = true)
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    listener.onFocusRegained()
                }
            }
        }, handler)
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!closed && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) listener.onBecomingNoisy()
        }
    }

    init {
        ContextCompat.registerReceiver(
            context,
            noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Before playback starts. False = refused (a call is going on): don't play. */
    fun requestFocus(): Boolean {
        if (closed) return false
        if (hasFocus) return true
        hasFocus = audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!hasFocus) AppLog.write("app.log", "audio focus refused (a call or another app is using the audio)")
        return hasFocus
    }

    /** What the session reports: playing or paused, where, and how fast. */
    fun setPlayback(playing: Boolean, positionMs: Long, rate: Float) {
        if (closed) return
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP,
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    positionMs.coerceAtLeast(0),
                    if (playing) rate else 0f,
                )
                .build(),
        )
    }

    fun setMetadata(title: String, lengthMs: Long, art: Bitmap?) {
        if (closed) return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, lengthMs.coerceAtLeast(0))
                .apply { if (art != null) putBitmap(MediaMetadata.METADATA_KEY_ART, art) }
                .build(),
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            context.unregisterReceiver(noisy)
        } catch (_: IllegalArgumentException) {
        }
        audioManager.abandonAudioFocusRequest(focusRequest)
        session.isActive = false
        session.release()
    }

    private companion object {
        const val SKIP_MS = 10_000L
    }
}
