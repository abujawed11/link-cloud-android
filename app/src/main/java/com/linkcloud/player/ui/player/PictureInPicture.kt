package com.linkcloud.player.ui.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import com.linkcloud.player.MainActivity
import com.linkcloud.player.R
import com.linkcloud.player.core.log.AppLog

/** The buttons in the picture-in-picture window. */
enum class PipControl { Rewind, PlayPause, Forward }

private const val ACTION_PIP_CONTROL = "com.linkcloud.player.PIP_CONTROL"
private const val EXTRA_CONTROL = "control"

/** Whether the app is in Android's picture-in-picture window right now. */
@Composable
fun rememberIsInPictureInPicture(): Boolean {
    val activity = LocalActivity.current as? ComponentActivity ?: return false
    var inPip by remember { mutableStateOf(activity.isInPictureInPictureMode) }
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode }
        activity.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity.removeOnPictureInPictureModeChangedListener(listener) }
    }
    return inPip
}

/**
 * Picture-in-picture for the player (PLAN.md 5.7): leaving the app with Home
 * while a video plays shrinks it into a small window instead of pausing it
 * (Android 12+ by itself, older versions through [MainActivity.onUserLeave]).
 * The window has the video's shape and three buttons: −10 s, play/pause,
 * +10 s. While paused, leaving the app does not enter PiP (it just pauses,
 * as decided). Closing the PiP window stops the activity, which pauses.
 *
 * @return true while in picture-in-picture (the screen then shows only the video).
 */
@Composable
fun rememberPictureInPicture(
    playing: Boolean,
    videoWidth: Int,
    videoHeight: Int,
    onControl: (PipControl) -> Unit,
): Boolean {
    val activity = LocalActivity.current as? ComponentActivity ?: return false
    val supported = remember(activity) {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    val inPip = rememberIsInPictureInPicture()
    val control by rememberUpdatedState(onControl)
    val playingNow by rememberUpdatedState(playing)
    val size by rememberUpdatedState(videoWidth to videoHeight)

    DisposableEffect(activity) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                PipControl.entries.getOrNull(intent.getIntExtra(EXTRA_CONTROL, -1))?.let { control(it) }
            }
        }
        ContextCompat.registerReceiver(
            activity,
            receiver,
            IntentFilter(ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // Android 8-11: no auto-enter, so enter when the user leaves with Home.
        val main = activity as? MainActivity
        val onLeave: () -> Unit = {
            if (supported && playingNow && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                try {
                    activity.enterPictureInPictureMode(pipParams(activity, true, size.first, size.second))
                } catch (e: Exception) {
                    AppLog.write("app.log", "picture-in-picture failed: $e")
                }
            }
        }
        main?.onUserLeave = onLeave

        onDispose {
            try {
                activity.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
            // Another video may have taken over already (picked while this one was in the mini player).
            if (main?.onUserLeave === onLeave) main.onUserLeave = null
            // Off the player screen, Home must not shrink the app into a window.
            if (supported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    activity.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
                }
            }
        }
    }

    // Keep the window's shape and buttons current; auto-enter only while playing.
    LaunchedEffect(activity, supported, playing, videoWidth, videoHeight) {
        if (!supported) return@LaunchedEffect
        try {
            activity.setPictureInPictureParams(pipParams(activity, playing, videoWidth, videoHeight))
        } catch (e: Exception) {
            AppLog.write("app.log", "picture-in-picture setup failed: $e")
        }
    }

    return inPip
}

private fun pipParams(context: Context, playing: Boolean, width: Int, height: Int): PictureInPictureParams {
    val builder = PictureInPictureParams.Builder()
    aspectRatio(width, height)?.let { builder.setAspectRatio(it) }
    builder.setActions(
        listOf(
            action(context, PipControl.Rewind, R.drawable.ic_pip_rewind, "Back 10 seconds"),
            if (playing) action(context, PipControl.PlayPause, R.drawable.ic_pip_pause, "Pause")
            else action(context, PipControl.PlayPause, R.drawable.ic_pip_play, "Play"),
            action(context, PipControl.Forward, R.drawable.ic_pip_forward, "Forward 10 seconds"),
        ),
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setAutoEnterEnabled(playing)
        builder.setSeamlessResizeEnabled(false) // video: resize with a crossfade, not by stretching frames
    }
    return builder.build()
}

// Android only accepts shapes between 1:2.39 and 2.39:1.
private fun aspectRatio(width: Int, height: Int): Rational? {
    if (width <= 0 || height <= 0) return null
    val ratio = (width.toDouble() / height).coerceIn(0.42, 2.38)
    return Rational((ratio * 1000).toInt(), 1000)
}

private fun action(context: Context, control: PipControl, icon: Int, title: String): RemoteAction {
    val intent = Intent(ACTION_PIP_CONTROL)
        .setPackage(context.packageName)
        .putExtra(EXTRA_CONTROL, control.ordinal)
    val pending = PendingIntent.getBroadcast(
        context,
        control.ordinal,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return RemoteAction(Icon.createWithResource(context, icon), title, title, pending)
}
