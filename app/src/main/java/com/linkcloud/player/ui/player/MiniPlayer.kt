package com.linkcloud.player.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.ui.home.ProgressBar

/** The mini player: a 16:9 box in the bottom-right corner, over the library. */
val MiniPlayerWidth = 224.dp
val MiniPlayerHeight = 126.dp
val MiniPlayerMargin = 12.dp

/** Extra space the library's screens leave at the bottom, so the mini player never hides their end (0 = none open). */
val LocalMiniPlayerInset = compositionLocalOf<Dp> { 0.dp }

/** What the mini player draws over its video. A tap anywhere else brings back the full player. */
@Composable
fun MiniPlayerOverlay(ui: PlayerUi, onExpand: () -> Unit, onTogglePlay: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().clickable(onClickLabel = "Open the full player", onClick = onExpand)) {
        if (ui.error != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)), contentAlignment = Alignment.Center) {
                Text(
                    "Can't play this file.\nTap for details.",
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        } else {
            MiniButton(
                when {
                    ui.vlc.ended -> Icons.Default.Replay
                    ui.playingOrHeld -> Icons.Default.Pause
                    else -> Icons.Default.PlayArrow
                },
                if (ui.playingOrHeld) "Pause" else "Play",
                Modifier.align(Alignment.BottomStart),
                onTogglePlay,
            )
            if (ui.vlc.lengthMs > 0) {
                ProgressBar(ui.vlc.timeMs.toFloat() / ui.vlc.lengthMs, Modifier.align(Alignment.BottomCenter))
            }
        }
        MiniButton(Icons.Default.Close, "Close the player", Modifier.align(Alignment.TopEnd), onClose)
    }
}

/** Small to look at, but a full-size touch target. */
@Composable
private fun MiniButton(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(32.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}
