package com.linkcloud.player.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.rememberUpdatedState
import com.linkcloud.player.MainActivity
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.BrightnessHigh
import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.linkcloud.player.player.MAX_VOLUME_PERCENT
import com.linkcloud.player.player.VideoScale
import com.linkcloud.player.ui.common.formatTime
import com.linkcloud.player.ui.theme.Accent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which bottom sheet is open. */
enum class PlayerSheet { None, Tracks, Speed, Aspect, More }

/** What a drag on the video is doing. */
private enum class DragMode { None, Seek, Volume, Brightness }

private enum class LevelKind { Volume, Brightness }

/** How long the volume / brightness bar stays after the last change. */
private const val LEVEL_HIDE_MS = 900L

private fun isInPip(activity: Activity?): Boolean = activity?.isInPictureInPictureMode == true

/**
 * The player: full-screen video (LibVLC), a Compose controls overlay and
 * touch gestures (PLAN.md 5.3):
 * - tap: show / hide controls; double-tap left / right: -10 / +10 s (tap again
 *   quickly to stack: +20, +30…)
 * - drag sideways: scrub; drag up/down on the right: volume, on the left: brightness
 * - pinch: Fit ⇄ Crop; long-press: 2x speed while held
 */
@Composable
fun PlayerScreen(onBack: () -> Unit, vm: PlayerViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var controlsVisible by remember { mutableStateOf(true) }
    var touchCount by remember { mutableIntStateOf(0) } // bumped on every touch: restarts auto-hide
    var locked by rememberSaveable { mutableStateOf(false) }
    var lockHintVisible by remember { mutableStateOf(false) }
    var landscape by rememberSaveable { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(PlayerSheet.None) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showRemaining by rememberSaveable { mutableStateOf(false) }

    // Double-tap streak: side (-1 left / +1 right), total seconds, last tap time.
    var streakSide by remember { mutableIntStateOf(0) }
    var streakSeconds by remember { mutableIntStateOf(0) }
    var streakAt by remember { mutableLongStateOf(0L) }

    // Drag gesture feedback.
    var dragMode by remember { mutableStateOf(DragMode.None) }
    var dragLevel by remember { mutableFloatStateOf(0f) } // volume / brightness 0..1
    var scrubTarget by remember { mutableLongStateOf(0L) }
    var scrubStart by remember { mutableLongStateOf(0L) }

    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // Volume / brightness indicator: a bar on the side being swiped (volume
    // right, brightness left), also shown for the volume buttons. Fades out
    // shortly after the finger lifts or the button is released.
    var levelKind by remember { mutableStateOf(LevelKind.Volume) }
    var levelShown by remember { mutableStateOf(false) }
    var levelValue by remember { mutableFloatStateOf(0f) }
    var levelTouch by remember { mutableIntStateOf(0) }
    // Volume as one level, 0..2: up to 1 = the phone's own volume, above 1 =
    // the phone at its maximum plus LibVLC's boost (up to 200 %).
    fun systemMax(): Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    fun volumeLevel(): Float {
        val max = systemMax()
        val system = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (system < max) {
            // Lowered elsewhere (e.g. Android's panel in PiP): the boost goes too.
            vm.setVolumeBoost(100)
            return system.toFloat() / max
        }
        return vm.volumeBoost / 100f
    }
    fun setVolumeLevel(level: Float) {
        val max = systemMax()
        if (level <= 1f) {
            vm.setVolumeBoost(100)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0)
        } else {
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < max) audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            vm.setVolumeBoost((level * 100).roundToInt())
        }
    }
    LaunchedEffect(levelTouch, dragMode) {
        if (levelShown && dragMode == DragMode.None) {
            delay(LEVEL_HIDE_MS)
            levelShown = false
        }
    }
    val pickSubtitles = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.addSubtitleFile(uri) { message -> scope.launch { snackbar.showSnackbar(message) } }
    }

    PlayerWindowEffect(activity, landscape = landscape, keepScreenOn = ui.playingOrHeld)
    val inPipNow by rememberUpdatedState(isInPip(activity))
    DisposableEffect(activity) {
        val main = activity as? MainActivity
        main?.onVolumeKey = { up ->
            if (inPipNow) {
                false // the small window can't show the bar: Android's panel
            } else {
                val atMax = audio.getStreamVolume(AudioManager.STREAM_MUSIC) >= systemMax()
                val boost = vm.volumeBoost
                when {
                    // Past the phone's maximum: the boost, in 10 % steps.
                    up && atMax -> vm.setVolumeBoost(boost + BOOST_STEP)
                    !up && boost > 100 -> vm.setVolumeBoost(boost - BOOST_STEP)
                    else -> audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                        0, // no FLAG_SHOW_UI: our own indicator instead
                    )
                }
                levelKind = LevelKind.Volume
                levelValue = volumeLevel()
                levelShown = true
                levelTouch++
                true
            }
        }
        onDispose { main?.onVolumeKey = null }
    }
    val inPip = rememberPictureInPicture(ui.vlc.playing, ui.vlc.videoWidth, ui.vlc.videoHeight) { control ->
        when (control) {
            PipControl.Rewind -> vm.skip(-SKIP_SECONDS * 1000L)
            PipControl.PlayPause -> vm.togglePlay()
            PipControl.Forward -> vm.skip(SKIP_SECONDS * 1000L)
        }
    }
    // The small window shows only the video.
    LaunchedEffect(inPip) {
        if (inPip) {
            sheet = PlayerSheet.None
            controlsVisible = false
        }
    }
    // Leaving the app pauses (decided 2026-12-13), unless it went into
    // picture-in-picture: that only pauses the activity, it doesn't stop it.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    BackHandler(enabled = locked || sheet != PlayerSheet.None) {
        when {
            sheet != PlayerSheet.None -> sheet = PlayerSheet.None
            else -> lockHintVisible = true
        }
    }

    // Auto-hide after 3 s while playing; always shown when paused.
    LaunchedEffect(controlsVisible, ui.playingOrHeld, touchCount, sheet) {
        if (controlsVisible && ui.playingOrHeld && sheet == PlayerSheet.None) {
            delay(3_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(lockHintVisible, touchCount) {
        if (lockHintVisible) {
            delay(2_500)
            lockHintVisible = false
        }
    }
    LaunchedEffect(streakAt) {
        if (streakSide != 0) {
            delay(STREAK_MS)
            streakSide = 0
            streakSeconds = 0
        }
    }

    fun doubleTapSkip(right: Boolean) {
        val side = if (right) 1 else -1
        streakSeconds = if (streakSide == side) streakSeconds + SKIP_SECONDS else SKIP_SECONDS
        streakSide = side
        streakAt = System.currentTimeMillis()
        vm.skip(side * SKIP_SECONDS * 1000L)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                VLCVideoLayout(ctx).also { view ->
                    view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) = vm.attachView(view)
                        override fun onViewDetachedFromWindow(v: View) = vm.detachView(view)
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPip) {
            // ───────── Gesture layer ─────────
            val edgePx = with(density) { 48.dp.toPx() } // leave the system's edge swipes alone
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(locked) {
                        detectTapGestures(
                            onTap = { offset ->
                                touchCount++
                                val right = offset.x > size.width / 2
                                val inStreak = streakSide != 0 && System.currentTimeMillis() - streakAt < STREAK_MS
                                when {
                                    locked -> lockHintVisible = !lockHintVisible
                                    inStreak && (streakSide == 1) == right -> doubleTapSkip(right)
                                    else -> controlsVisible = !controlsVisible
                                }
                            },
                            onDoubleTap = { offset ->
                                touchCount++
                                if (locked) {
                                    lockHintVisible = true
                                } else {
                                    // The middle third toggles play/pause, the sides skip.
                                    val third = size.width / 3
                                    when {
                                        offset.x < third -> doubleTapSkip(right = false)
                                        offset.x > size.width - third -> doubleTapSkip(right = true)
                                        else -> vm.togglePlay()
                                    }
                                }
                            },
                            onLongPress = {
                                if (!locked && ui.vlc.playing) vm.setHoldingFast(true)
                            },
                            onPress = {
                                tryAwaitRelease()
                                vm.setHoldingFast(false)
                            },
                        )
                    }
                    .pointerInput(locked) {
                        if (locked) return@pointerInput
                        var start = Offset.Zero
                        var total = Offset.Zero
                        detectDragGestures(
                            onDragStart = { offset ->
                                start = offset
                                total = Offset.Zero
                                dragMode = DragMode.None
                            },
                            onDragEnd = {
                                if (dragMode == DragMode.Seek) vm.seekTo(scrubTarget)
                                dragMode = DragMode.None
                            },
                            onDragCancel = { dragMode = DragMode.None },
                            onDrag = { change, amount ->
                                change.consume()
                                total += amount
                                if (dragMode == DragMode.None) {
                                    if (start.y < edgePx || start.y > size.height - edgePx) return@detectDragGestures
                                    dragMode = when {
                                        abs(total.x) > abs(total.y) -> {
                                            scrubStart = vm.currentTimeMs()
                                            scrubTarget = scrubStart
                                            DragMode.Seek
                                        }
                                        start.x > size.width / 2 -> {
                                            dragLevel = volumeLevel()
                                            levelKind = LevelKind.Volume
                                            levelValue = dragLevel
                                            levelShown = true
                                            DragMode.Volume
                                        }
                                        else -> {
                                            dragLevel = currentBrightness(activity)
                                            levelKind = LevelKind.Brightness
                                            levelValue = dragLevel
                                            levelShown = true
                                            DragMode.Brightness
                                        }
                                    }
                                }
                                when (dragMode) {
                                    DragMode.Seek -> {
                                        // A full screen width = 2 minutes.
                                        val delta = (total.x / size.width * SCRUB_FULL_WIDTH_MS).toLong()
                                        val length = ui.vlc.lengthMs
                                        scrubTarget = (scrubStart + delta).coerceIn(0, if (length > 0) length else Long.MAX_VALUE)
                                    }
                                    DragMode.Volume -> {
                                        // Past 100 % the swipe carries on into the boost (up to 200 %).
                                        dragLevel = (dragLevel - amount.y / size.height * 1.2f)
                                            .coerceIn(0f, MAX_VOLUME_PERCENT / 100f)
                                        setVolumeLevel(dragLevel)
                                        levelValue = volumeLevel() // the real step (phones have ~15-25)
                                    }
                                    DragMode.Brightness -> {
                                        dragLevel = (dragLevel - amount.y / size.height * 1.2f).coerceIn(0.01f, 1f)
                                        setBrightness(activity, dragLevel)
                                        levelValue = dragLevel
                                    }
                                    DragMode.None -> Unit
                                }
                            },
                        )
                    }
                    // Innermost, so it sees two-finger moves first and consumes them.
                    .pointerInput(locked) {
                        if (locked) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var zoom = 1f
                            var done = false
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    zoom *= event.calculateZoom()
                                    if (!done && (zoom > 1.15f || zoom < 0.87f)) {
                                        done = true
                                        val next = if (zoom > 1f) VideoScale.Crop else VideoScale.Fit
                                        vm.setScale(next)
                                        scope.launch { snackbar.showSnackbar(next.label) }
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
            )

            // ───────── Feedback overlays ─────────
            DoubleTapFeedback(streakSide, streakSeconds)

            when (dragMode) {
                DragMode.Seek -> CenterBadge {
                    val delta = scrubTarget - scrubStart
                    Text(formatTime(scrubTarget), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Text(
                        (if (delta >= 0) "+" else "−") + formatTime(abs(delta)),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 15.sp,
                    )
                }
                DragMode.Volume, DragMode.Brightness, DragMode.None -> Unit
            }

            // The volume / brightness bar, on the side it belongs to.
            AnimatedVisibility(
                visible = levelShown && !inPip,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(if (levelKind == LevelKind.Volume) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 40.dp),
            ) {
                LevelBar(levelKind, levelValue)
            }

            if (ui.settings.holdingFast) {
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 24.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("2×", color = Color.White, fontWeight = FontWeight.Bold)
                    Icon(Icons.Default.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (ui.error == null && (ui.loading || ui.buffering != null || ui.stream.netText != null)) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Accent)
                val text = when {
                    ui.reconnecting -> "Connection lost - reconnecting…"
                    ui.loading -> "Loading…"
                    else -> ui.stream.netText ?: "Buffering… ${ui.buffering?.toInt() ?: 0}%"
                }
                if (!inPip) Text(text, color = Color.White, modifier = Modifier.padding(top = 12.dp))
            }
        }

        if (!inPip) {
            if (showInfo && ui.vlc.info.isNotEmpty()) {
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.displayCutout)
                        .padding(start = 16.dp, top = 72.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(8.dp))
                        .padding(12.dp),
                ) {
                    (ui.vlc.info + "Decoding: ${if (ui.settings.hardware) "hardware (if supported)" else "software"}").forEach {
                        Text(it, color = Color.White, fontSize = 12.sp)
                    }
                }
            }

            // ───────── Controls ─────────
            AnimatedVisibility(
                visible = !locked && ui.error == null && (controlsVisible || !ui.playingOrHeld),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                PlayerControls(
                    ui = ui,
                    showRemaining = showRemaining,
                    onBack = onBack,
                    onTogglePlay = { vm.togglePlay(); touchCount++ },
                    onSkip = { vm.skip(it); touchCount++ },
                    onSeek = { vm.seekTo(it); touchCount++ },
                    onScrubbing = { touchCount++ },
                    onToggleRemaining = { showRemaining = !showRemaining; touchCount++ },
                    onRotate = { landscape = !landscape; touchCount++ },
                    onLock = {
                        locked = true
                        lockHintVisible = true
                        controlsVisible = false
                    },
                    onOpenSheet = { sheet = it },
                    preview = vm.storyboard,
                )
            }

            // Locked: only an unlock button, shown on tap.
            AnimatedVisibility(
                visible = locked && lockHintVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterStart).windowInsetsPadding(WindowInsets.displayCutout),
            ) {
                Button(
                    onClick = {
                        locked = false
                        lockHintVisible = false
                        controlsVisible = true
                        touchCount++
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.7f), contentColor = Color.White),
                    modifier = Modifier.padding(start = 24.dp),
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Tap to unlock")
                }
            }
        }

        ui.error?.let { message ->
            ErrorPanel(
                message = message,
                canTrySoftware = ui.canTrySoftware,
                onRetry = vm::retry,
                onSoftware = { vm.setHardwareDecoding(false) },
                onBack = onBack,
            )
        }

        if (!inPip) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
    }

    PlayerSheets(
        sheet = if (inPip) PlayerSheet.None else sheet,
        ui = ui,
        showInfo = showInfo,
        onDismiss = { sheet = PlayerSheet.None },
        onAudio = vm::selectAudio,
        onSubtitle = vm::selectSubtitle,
        onLoadSubtitles = { pickSubtitles.launch(arrayOf("*/*")) },
        onRate = vm::setRate,
        onScale = vm::setScale,
        onAudioDelay = vm::setAudioDelay,
        onSubtitleDelay = vm::setSubtitleDelay,
        onHardware = vm::setHardwareDecoding,
        onInfo = { showInfo = it },
    )
}

private const val SKIP_SECONDS = 10
private const val STREAK_MS = 800L
private const val SCRUB_FULL_WIDTH_MS = 120_000f
/** Volume button step inside the boost zone, in %. */
private const val BOOST_STEP = 10

/** The boost zone of the volume bar. */
private val BoostRed = Color(0xFFE50914)

/** "+20 s" on the side that was double-tapped, over a soft half-circle. */
@Composable
private fun DoubleTapFeedback(side: Int, seconds: Int) {
    AnimatedVisibility(visible = side != 0, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            val right = side > 0
            Box(
                Modifier
                    .align(if (right) Alignment.CenterEnd else Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.35f)
                    .background(
                        Brush.horizontalGradient(
                            if (right) listOf(Color.Transparent, Color.White.copy(alpha = 0.12f))
                            else listOf(Color.White.copy(alpha = 0.12f), Color.Transparent),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        if (right) Icons.Default.FastForward else Icons.Default.FastRewind,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                    Text("${if (right) "+" else "−"}$seconds s", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CenterBadge(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

@Composable
private fun LevelBar(kind: LevelKind, level: Float) {
    // Volume can go to 2 (200 %): the bar fills white to 100 %, then red
    // rises over it for the boost, so the same bar height means 100 more.
    val shown by animateFloatAsState(level.coerceIn(0f, 1f), animationSpec = tween(90), label = "level")
    val boost by animateFloatAsState((level - 1f).coerceIn(0f, 1f), animationSpec = tween(90), label = "boost")
    val boosted = kind == LevelKind.Volume && level > 1f
    val tint = if (boosted) BoostRed else Color.White
    val icon = when (kind) {
        LevelKind.Volume -> when {
            level <= 0f -> Icons.AutoMirrored.Filled.VolumeOff
            level < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
            else -> Icons.AutoMirrored.Filled.VolumeUp
        }
        LevelKind.Brightness -> when {
            level < 0.34f -> Icons.Default.BrightnessLow
            level < 0.67f -> Icons.Default.BrightnessMedium
            else -> Icons.Default.BrightnessHigh
        }
    }
    Column(
        Modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("${(level * 100).roundToInt()}", color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        // Fills from the bottom, like the level itself.
        Box(
            Modifier
                .padding(vertical = 10.dp)
                .width(8.dp)
                .height(150.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.25f)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(shown).background(Color.White))
            if (boost > 0f) Box(Modifier.fillMaxWidth().fillMaxHeight(boost).background(BoostRed))
        }
        Icon(
            icon,
            contentDescription = when {
                boosted -> "Volume boost"
                kind == LevelKind.Volume -> "Volume"
                else -> "Brightness"
            },
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun ErrorPanel(message: String, canTrySoftware: Boolean, onRetry: () -> Unit, onSoftware: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(message, color = Color.White, textAlign = TextAlign.Center, fontSize = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) { Text("Retry", fontWeight = FontWeight.Bold) }
                if (canTrySoftware) {
                    OutlinedButton(onClick = onSoftware) { Text("Try software decoding", color = Color.White) }
                }
                OutlinedButton(onClick = onBack) { Text("Back", color = Color.White) }
            }
        }
    }
}

private fun currentBrightness(activity: Activity?): Float {
    val window = activity?.window ?: return 0.5f
    val set = window.attributes.screenBrightness
    if (set >= 0f) return set
    // Not overridden yet: start from the system setting (0..255).
    return runCatching {
        Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    }.getOrDefault(0.5f)
}

private fun setBrightness(activity: Activity?, level: Float) {
    val window = activity?.window ?: return
    window.attributes = window.attributes.apply { screenBrightness = level }
}

/**
 * While the player is open: landscape (or portrait after Rotate), system bars
 * hidden, screen on while playing. Restored when leaving, including the
 * screen brightness a gesture may have changed.
 */
@Composable
private fun PlayerWindowEffect(activity: Activity?, landscape: Boolean, keepScreenOn: Boolean) {
    activity ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previousOrientation = activity.requestedOrientation
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            activity.requestedOrientation = previousOrientation
        }
    }
    DisposableEffect(activity, landscape) {
        activity.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        onDispose { }
    }
    DisposableEffect(activity, keepScreenOn) {
        if (keepScreenOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { }
    }
}
