package com.linkcloud.player.ui.spike

import com.linkcloud.player.ui.common.formatTime
import android.content.pm.ActivityInfo
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout

@Composable
fun SpikePlayerScreen(onBack: () -> Unit, vm: SpikePlayerViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var controlsVisible by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    // Bumped on every touch, so auto-hide restarts its countdown.
    var touchCount by remember { mutableIntStateOf(0) }

    FullscreenPlayerEffect()
    // Leaving the app pauses (background playback comes with Phase 4).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    LaunchedEffect(controlsVisible, ui.playing, touchCount) {
        if (controlsVisible && ui.playing) {
            delay(3500)
            controlsVisible = false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { context ->
                VLCVideoLayout(context).also { view ->
                    view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) = vm.attachView(view)
                        override fun onViewDetachedFromWindow(v: View) = vm.detachView(view)
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Gesture layer: tap = show/hide controls, double-tap left/right = -10/+10 s.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            touchCount++
                        },
                        onDoubleTap = { offset ->
                            vm.skip(if (offset.x < size.width / 2) -10_000 else 10_000)
                            touchCount++
                        },
                    )
                },
        )

        if (ui.error == null && (ui.loading || ui.bufferingPercent != null)) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color.White)
                ui.bufferingPercent?.let {
                    Text("Buffering ${it.toInt()}%", color = Color.White, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }

        ui.error?.let { message ->
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(message, color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = vm::retry) { Text("Retry") }
                    Button(onClick = vm::toggleHardwareDecoding) {
                        Text(if (ui.hardwareDecoding) "Retry with software decoding" else "Retry with hardware decoding")
                    }
                }
            }
        }

        if (showInfo && ui.info.isNotEmpty()) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(start = 16.dp, top = 72.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(8.dp))
                    .padding(12.dp),
            ) {
                ui.info.forEach { Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall) }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible || !ui.playing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Controls(
                ui = ui,
                onBack = onBack,
                onTogglePlay = { vm.togglePlay(); touchCount++ },
                onSkip = { vm.skip(it); touchCount++ },
                onSeek = { vm.seekTo(it); touchCount++ },
                onAudio = vm::selectAudio,
                onSubtitle = vm::selectSubtitle,
                onRate = vm::cycleRate,
                onScale = vm::cycleScale,
                onHardware = vm::toggleHardwareDecoding,
                onInfo = { showInfo = !showInfo },
                onTouch = { touchCount++ },
            )
        }
    }
}

@Composable
private fun Controls(
    ui: PlayerUiState,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkip: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onAudio: (Int) -> Unit,
    onSubtitle: (Int) -> Unit,
    onRate: () -> Unit,
    onScale: () -> Unit,
    onHardware: () -> Unit,
    onInfo: () -> Unit,
    onTouch: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        // Top bar
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                ui.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onHardware) { Text(if (ui.hardwareDecoding) "HW" else "SW", color = Color.White) }
            TextButton(onClick = onRate) { Text("${ui.rate}x", color = Color.White) }
            TrackMenu(Icons.Default.Audiotrack, "Audio track", ui.audioTracks, ui.audioTrack, onAudio, onTouch)
            TrackMenu(Icons.Default.Subtitles, "Subtitles", ui.subtitleTracks, ui.subtitleTrack, onSubtitle, onTouch)
            IconButton(onClick = onScale) {
                Icon(Icons.Default.AspectRatio, contentDescription = "Aspect ratio", tint = Color.White)
            }
            IconButton(onClick = onInfo) { Icon(Icons.Default.Info, contentDescription = "Info", tint = Color.White) }
        }

        // Centre buttons
        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onSkip(-10_000) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Default.Replay10, contentDescription = "Back 10 seconds", tint = Color.White, modifier = Modifier.size(40.dp))
            }
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(72.dp)) {
                val icon = when {
                    ui.ended -> Icons.Default.Replay
                    ui.playing -> Icons.Default.Pause
                    else -> Icons.Default.PlayArrow
                }
                Icon(icon, contentDescription = "Play/pause", tint = Color.White, modifier = Modifier.size(56.dp))
            }
            IconButton(onClick = { onSkip(10_000) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Default.Forward10, contentDescription = "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(40.dp))
            }
        }

        // Seek bar
        var dragFraction by remember { mutableStateOf<Float?>(null) }
        val length = ui.lengthMs
        val fraction = dragFraction ?: if (length > 0) (ui.timeMs.toFloat() / length).coerceIn(0f, 1f) else 0f
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatTime(dragFraction?.let { (it * length).toLong() } ?: ui.timeMs), color = Color.White)
            Spacer(Modifier.width(12.dp))
            Slider(
                value = fraction,
                onValueChange = { dragFraction = it; onTouch() },
                onValueChangeFinished = {
                    dragFraction?.let { onSeek((it * length).toLong()) }
                    dragFraction = null
                },
                enabled = length > 0,
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(formatTime(length), color = Color.White)
        }
    }
}

@Composable
private fun TrackMenu(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tracks: List<TrackItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onTouch: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true; onTouch() }, enabled = tracks.isNotEmpty()) {
            Icon(icon, contentDescription = label, tint = if (tracks.isNotEmpty()) Color.White else Color.Gray)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            tracks.forEach { track ->
                DropdownMenuItem(
                    text = { Text((if (track.id == selected) "✓ " else "    ") + track.name) },
                    onClick = { onSelect(track.id); open = false },
                )
            }
        }
    }
}

/** Landscape, system bars hidden, screen kept on - while the player is open. */
@Composable
private fun FullscreenPlayerEffect() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previousOrientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.requestedOrientation = previousOrientation
        }
    }
}
