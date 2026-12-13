package com.linkcloud.player

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.linkcloud.player.ui.AppNavHost
import com.linkcloud.player.ui.theme.LinkCloudPlayerTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    /**
     * Set by the player screen while a video plays: enters picture-in-picture
     * when the user leaves with Home (Android 8-11; 12+ does it by itself).
     */
    var onUserLeave: (() -> Unit)? = null

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        onUserLeave?.invoke()
    }

    /**
     * Set by the player screen: the volume buttons change the volume with the
     * player's own indicator instead of Android's panel. Returns false to
     * leave a key to Android (e.g. in picture-in-picture).
     */
    var onVolumeKey: ((up: Boolean) -> Boolean)? = null

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val up = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> true
            KeyEvent.KEYCODE_VOLUME_DOWN -> false
            else -> return super.onKeyDown(keyCode, event)
        }
        // Held down: Android repeats onKeyDown, so the volume keeps moving.
        return onVolumeKey?.invoke(up) == true || super.onKeyDown(keyCode, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always light status-bar icons: the app is always dark, even when the
        // phone uses a light theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            LinkCloudPlayerTheme {
                // The Surface sets the dark background and, just as important,
                // the default text/icon colour (light): without it, any Text
                // without its own colour is drawn black.
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                ) {
                    AppNavHost()
                }
            }
        }
    }
}
