package com.linkcloud.player.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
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
import android.view.OrientationEventListener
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
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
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
import com.linkcloud.player.data.library.LibraryCard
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
 *
 * A video opens on its page: the picture at the top, its details and what to
 * watch next below ([PlayerPage]). Turning the phone, the button or a swipe up
 * goes to full screen, which has all the gestures above; on the page only the
 * taps work, and a swipe down shrinks to the mini player.
 *
 * With [mini] the same screen is laid out small over the library, showing the
 * video and [MiniPlayerOverlay]. The video view stays where it is in the
 * composition, so shrinking and growing never interrupts playback.
 *
 * @param onBack closes the player.
 * @param onPlay another video was picked on the page.
 */
@Composable
fun PlayerScreen(
    mini: Boolean,
    onBack: () -> Unit,
    onMinimize: () -> Unit,
    onExpand: () -> Unit,
    onPlay: (LibraryCard) -> Unit,
    vm: PlayerViewModel = hiltViewModel(),
) {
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
    /** Full screen, or the video's page. Kept while in the mini player or picture-in-picture. */
    var fullscreen by rememberSaveable { mutableStateOf(vm.alwaysFullscreen) }
    var landscape by rememberSaveable { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(PlayerSheet.None) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showRemaining by rememberSaveable { mutableStateOf(false) }

    // Double-tap streak: side (-1 left / +1 right), total seconds, last tap time.
    var streakSide by remember { mutableIntStateOf(0) }
    var streakSeconds by remember { mutableIntStateOf(0) }
    var streakAt by remember { mutableLongStateOf(0L) }
    // Where the last skip tap landed (the ripple) and a counter that restarts
    // the tap animations.
    var tapAt by remember { mutableStateOf(Offset.Zero) }
    var tapKey by remember { mutableIntStateOf(0) }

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

    // In the mini player the window is the library's: its orientation, system bars and brightness.
    if (!mini && fullscreen) FullscreenEffect(activity)
    // Not at all in the mini player: a video being replaced must not reset what the new one has set.
    if (!mini) PlayerOrientation(
        activity,
        when {
            !fullscreen -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        },
    )
    KeepScreenOn(activity, ui.playingOrHeld)
    val smallNow by rememberUpdatedState(mini || !fullscreen || isInPip(activity))
    DisposableEffect(activity) {
        val main = activity as? MainActivity
        val onKey: (Boolean) -> Boolean = { up ->
            if (smallNow) {
                // A small picture can't show the bar: Android's panel. The boost goes first.
                if (!up && vm.volumeBoost > 100) vm.setVolumeBoost(100)
                false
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
        main?.onVolumeKey = onKey
        // Another video may have taken over already (picked while this one was in the mini player).
        onDispose { if (main?.onVolumeKey === onKey) main.onVolumeKey = null }
    }
    val inPip = rememberPictureInPicture(ui.vlc.playing, ui.vlc.videoWidth, ui.vlc.videoHeight) { control ->
        when (control) {
            PipControl.Rewind -> vm.skip(-SKIP_SECONDS * 1000L)
            PipControl.PlayPause -> vm.togglePlay()
            PipControl.Forward -> vm.skip(SKIP_SECONDS * 1000L)
        }
    }
    // The small window shows only the video; the mini player adds its own few buttons.
    val showMini = mini && !inPip
    val small = mini || inPip
    val page = !small && !fullscreen

    // An upright video (shot on a phone) stays upright in full screen. Read when
    // needed: the gesture handler that calls this is older than the video's size.
    fun isUpright() = ui.vlc.videoHeight > ui.vlc.videoWidth
    fun enterFullscreen() {
        landscape = !isUpright()
        fullscreen = true
        touchCount++
    }
    fun minimize() {
        fullscreen = vm.alwaysFullscreen // growing back opens it like a new video
        onMinimize()
    }
    /** Back: full screen → page → closed. With "Always open in full screen" there is no page to go back to. */
    fun leave() {
        if (fullscreen && !vm.alwaysFullscreen) fullscreen = false else onBack()
    }
    FullscreenOnTurn(
        activity,
        active = !small,
        fullscreen = fullscreen,
        allowed = !locked && if (fullscreen) landscape && !ui.settings.alwaysFullscreen else !isUpright(),
    ) { turnedSideways -> if (turnedSideways) enterFullscreen() else fullscreen = false }
    LaunchedEffect(small) {
        if (small) {
            sheet = PlayerSheet.None
            controlsVisible = false
            dragMode = DragMode.None
        } else {
            controlsVisible = true
        }
    }
    // Leaving the app pauses (decided 2026-12-13), unless it went into
    // picture-in-picture: that only pauses the activity, it doesn't stop it.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }

    // In the mini player Back belongs to the library. Composed anew each time
    // the player grows, so it comes before the library's own back handling.
    if (!mini) {
        BackHandler {
            when {
                sheet != PlayerSheet.None -> sheet = PlayerSheet.None
                locked -> lockHintVisible = true
                else -> leave()
            }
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

    // VLC reports "buffering" for a moment after every seek, even into video
    // that's already downloaded: only show the spinner if it lasts.
    val bufferingNow = ui.buffering != null
    var bufferingLong by remember { mutableStateOf(false) }
    LaunchedEffect(bufferingNow) {
        bufferingLong = false
        if (bufferingNow) {
            delay(SPINNER_DELAY_MS)
            bufferingLong = true
        }
    }
    // Read inside the gesture handler, which outlives this composition.
    val playingNow by rememberUpdatedState(ui.vlc.playing)
    val spinnerShown = ui.error == null && (ui.loading || ui.stream.netText != null || (bufferingNow && bufferingLong))

    /** A skip tap on [side] (-1 left, +1 right) at [at]; stacks while the streak lasts. */
    fun doubleTapSkip(side: Int, at: Offset) {
        streakSeconds = if (streakSide == side) streakSeconds + SKIP_SECONDS else SKIP_SECONDS
        streakSide = side
        streakAt = System.currentTimeMillis()
        tapAt = at
        tapKey++
        vm.skip(side * SKIP_SECONDS * 1000L)
    }

    Box(Modifier.fillMaxSize().background(Color.Black).then(if (page) Modifier.statusBarsPadding() else Modifier)) {
        // The video: the whole screen, or the top of the page. One view in one
        // place of the composition, so changing size never interrupts it.
        Box(if (page) Modifier.fillMaxWidth().height(pageVideoHeight()) else Modifier.fillMaxSize()) {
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

            if (!small) {
                // ───────── Gesture layer ─────────
                val edgePx = with(density) { 48.dp.toPx() } // leave the system's edge swipes alone
                Box(
                    Modifier
                        .fillMaxSize()
                        // Taps, written out by hand rather than detectTapGestures:
                        // that one waits ~300 ms after every tap for a possible
                        // second one, so during a skip streak quick taps were slow
                        // and pairs of them merged into one double-tap (lost +10s).
                        .pointerInput(locked) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                touchCount++
                                // Left third / middle / right third: -1 / 0 / +1.
                                fun sideOf(x: Float): Int = when {
                                    x < size.width / 3f -> -1
                                    x > size.width * 2 / 3f -> 1
                                    else -> 0
                                }
                                // In a skip streak a single tap on a side counts at once.
                                val inStreak = !locked && streakSide != 0 &&
                                    System.currentTimeMillis() - streakAt < STREAK_MS
                                var cancelled = false
                                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                    waitForUpOrCancellation().also { if (it == null) cancelled = true }
                                }
                                if (cancelled) return@awaitEachGesture // became a drag or a pinch
                                if (up == null) {
                                    // Long-press: 2x while held.
                                    val fast = !locked && playingNow
                                    if (fast) vm.setHoldingFast(true)
                                    do {
                                        val event = awaitPointerEvent()
                                    } while (event.changes.any { it.pressed })
                                    if (fast) vm.setHoldingFast(false)
                                    return@awaitEachGesture
                                }
                                val downSide = sideOf(down.position.x)
                                if (inStreak && downSide != 0) {
                                    doubleTapSkip(downSide, down.position)
                                    return@awaitEachGesture
                                }
                                // A second tap soon after = a double tap, acted on as
                                // soon as the finger comes down.
                                val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                                    awaitFirstDown()
                                }
                                if (second == null) {
                                    if (locked) lockHintVisible = !lockHintVisible else controlsVisible = !controlsVisible
                                    return@awaitEachGesture
                                }
                                touchCount++
                                val secondSide = sideOf(second.position.x)
                                when {
                                    locked -> lockHintVisible = true
                                    secondSide != 0 -> doubleTapSkip(secondSide, second.position)
                                    else -> vm.togglePlay() // the middle third
                                }
                                waitForUpOrCancellation()
                            }
                        }
                        .pointerInput(locked, page) {
                            if (locked) return@pointerInput
                            if (page) {
                                // The picture is too small for the full-screen swipes: down = mini player, up = full screen.
                                var moved = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { moved = 0f },
                                    onDragEnd = {
                                        if (moved > edgePx) minimize() else if (moved < -edgePx) enterFullscreen()
                                    },
                                ) { change, amount ->
                                    change.consume()
                                    moved += amount
                                }
                                return@pointerInput
                            }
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
                        .pointerInput(locked, page) {
                            if (locked || page) return@pointerInput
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
                DoubleTapFeedback(streakSide, streakSeconds, tapKey, tapAt)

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
                    visible = levelShown,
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

            if (spinnerShown) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Accent)
                    val text = when {
                        ui.reconnecting -> "Connection lost - reconnecting…"
                        ui.loading -> "Loading…"
                        else -> ui.stream.netText ?: "Buffering… ${ui.buffering?.toInt() ?: 0}%"
                    }
                    if (!small) Text(text, color = Color.White, modifier = Modifier.padding(top = 12.dp))
                }
            }

            if (!small) {
                if (showInfo && !page && ui.vlc.info.isNotEmpty()) {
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
                        spinnerShown = spinnerShown,
                        showRemaining = showRemaining,
                        page = page,
                        onBack = ::leave,
                        onFullscreen = { if (page) enterFullscreen() else { fullscreen = false } },
                        onMinimize = ::minimize,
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

            if (showMini) MiniPlayerOverlay(ui, onExpand = onExpand, onTogglePlay = vm::togglePlay, onClose = onBack)

            ui.error?.takeIf { !showMini }?.let { message ->
                ErrorPanel(
                    message = message,
                    canTrySoftware = ui.canTrySoftware,
                    onRetry = vm::retry,
                    onSoftware = { vm.setHardwareDecoding(false) },
                    onBack = onBack,
                )
            }

            if (!small && !page) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
        }
        if (page) {
            PlayerPage(
                title = ui.title,
                snackbar = snackbar,
                onPlay = onPlay,
                modifier = Modifier.padding(top = pageVideoHeight()),
            )
        }
    }

    PlayerSheets(
        sheet = if (small) PlayerSheet.None else sheet,
        ui = ui,
        showInfo = showInfo,
        onDismiss = { sheet = PlayerSheet.None },
        onAudio = vm::selectAudio,
        onSubtitle = vm::selectSubtitle,
        onRemoveSubtitle = vm::removeSubtitle,
        onLoadSubtitles = { pickSubtitles.launch(arrayOf("*/*")) },
        onRate = vm::setRate,
        onScale = vm::setScale,
        onAudioDelay = vm::setAudioDelay,
        onSubtitleDelay = vm::setSubtitleDelay,
        onHardware = vm::setHardwareDecoding,
        onInfo = { showInfo = it },
        onAlwaysFullscreen = vm::setAlwaysFullscreen,
    )
}

private const val SKIP_SECONDS = 10
private const val STREAK_MS = 800L
/** VLC's short "buffering" after a seek stays hidden unless it lasts this long. */
private const val SPINNER_DELAY_MS = 600L
/** Width of the skip panel at its widest, as a fraction of the screen. */
private const val SKIP_PANEL_FRACTION = 0.36f
private const val SCRUB_FULL_WIDTH_MS = 120_000f
/** Volume button step inside the boost zone, in %. */
private const val BOOST_STEP = 10

/** The boost zone of the volume bar. */
private val BoostRed = Color(0xFFE50914)

/** The last streak shown, kept while the panel fades out (the streak itself resets to 0). */
private class ShownSkip(var side: Int = 1, var seconds: Int = 0)

/**
 * Skip feedback on the tapped side: a darker curved panel against the edge,
 * three chevrons lighting up in turn in the skip direction, "+30" with
 * "seconds" under it (bouncing on each tap) and a ripple from the tap.
 */
@Composable
private fun DoubleTapFeedback(side: Int, seconds: Int, tapKey: Int, tapAt: Offset) {
    val shown = remember { ShownSkip() }
    if (side != 0) {
        shown.side = side
        shown.seconds = seconds
    }
    val right = shown.side > 0

    // Restarted on every tap.
    val ripple = remember { Animatable(1f) }
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(tapKey) {
        if (tapKey == 0) return@LaunchedEffect
        launch {
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(450, easing = LinearOutSlowInEasing))
        }
        launch {
            bounce.snapTo(1.25f)
            bounce.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium))
        }
    }

    AnimatedVisibility(
        visible = side != 0,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(300)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(Modifier.fillMaxSize()) {
            // The panel: the inner half of a tall oval centred on the screen
            // edge, so its border curves in toward the middle.
            Canvas(Modifier.fillMaxSize()) {
                val panelWidth = size.width * SKIP_PANEL_FRACTION
                val left = if (right) size.width - panelWidth else -panelWidth
                val oval = Path().apply {
                    addOval(Rect(left, -size.height * 0.3f, left + panelWidth * 2, size.height * 1.3f))
                }
                clipPath(oval) {
                    drawRect(Color.Black.copy(alpha = 0.3f))
                    val p = ripple.value
                    if (p < 1f) {
                        drawCircle(
                            Color.White.copy(alpha = 0.25f * (1f - p)),
                            radius = panelWidth * 1.3f * p,
                            center = tapAt,
                        )
                    }
                }
            }

            // Chevrons light up one after another, looping while shown.
            val phase by rememberInfiniteTransition(label = "chevrons").animateFloat(
                initialValue = 0f,
                targetValue = 3f,
                animationSpec = infiniteRepeatable(tween(750, easing = LinearEasing)),
                label = "chevronPhase",
            )
            Column(
                Modifier
                    .align(if (right) Alignment.CenterEnd else Alignment.CenterStart)
                    .fillMaxWidth(SKIP_PANEL_FRACTION),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row {
                    // Index 0 lights first: leftmost going forward, rightmost going back.
                    val order = if (right) listOf(0, 1, 2) else listOf(2, 1, 0)
                    order.forEach { i ->
                        val lit = (1f - abs(phase - (i + 0.5f))).coerceAtLeast(0f)
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer {
                                    alpha = 0.3f + 0.7f * lit
                                    scaleX = if (right) 1f else -1f
                                },
                        )
                    }
                }
                Text(
                    "${if (right) "+" else "−"}${shown.seconds}",
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .graphicsLayer {
                            scaleX = bounce.value
                            scaleY = bounce.value
                        },
                )
                Text("seconds", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ErrorPanel(message: String, canTrySoftware: Boolean, onRetry: () -> Unit, onSoftware: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(message, color = Color.White, textAlign = TextAlign.Center, fontSize = 16.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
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
 * In full screen: system bars hidden. Restored after it, including the screen
 * brightness a gesture may have changed.
 */
@Composable
private fun FullscreenEffect(activity: Activity?) {
    activity ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            window.attributes = window.attributes.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }
}

@Composable
private fun PlayerOrientation(activity: Activity?, orientation: Int) {
    activity ?: return
    DisposableEffect(activity, orientation) {
        activity.requestedOrientation = orientation
        onDispose { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}

/** The video's height at the top of its page: 16:9, but never more than about half the screen (tablets). */
@Composable
private fun pageVideoHeight(): Dp {
    val screen = LocalConfiguration.current
    return (screen.screenWidthDp * 9f / 16f).coerceAtMost(screen.screenHeightDp * 0.55f).dp
}

/**
 * Turning the phone sideways opens full screen, turning it upright leaves it.
 * The page and full screen each lock their own orientation, so this watches
 * how the phone is held. After a change made with a button, it waits until the
 * phone is held to match before reacting again: full screen opened upright by
 * the button doesn't close at once.
 *
 * Off when Android's auto-rotate is off, and on tablets (used either way up).
 *
 * @param allowed whether turning the phone may change the current state.
 */
@Composable
private fun FullscreenOnTurn(
    activity: Activity?,
    active: Boolean,
    fullscreen: Boolean,
    allowed: Boolean,
    onTurned: (sideways: Boolean) -> Unit,
) {
    activity ?: return
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    val isFullscreen by rememberUpdatedState(fullscreen)
    val isAllowed by rememberUpdatedState(allowed)
    val turned by rememberUpdatedState(onTurned)
    DisposableEffect(activity, active && phone) {
        if (!active || !phone) return@DisposableEffect onDispose { }
        val listener = object : OrientationEventListener(activity) {
            private var last = isFullscreen
            private var ready = !isFullscreen // opened while the phone is already sideways: go to full screen

            override fun onOrientationChanged(degrees: Int) {
                val sideways = when (degrees) {
                    in 65..115, in 245..295 -> true
                    in 0..25, in 335..359 -> false
                    else -> return // in between, or lying flat (-1)
                }
                if (isFullscreen != last) {
                    last = isFullscreen
                    ready = false
                }
                if (sideways == isFullscreen) ready = true
                else if (ready && isAllowed && autoRotateOn(activity)) turned(sideways)
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
}

private fun autoRotateOn(context: Context): Boolean =
    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1

/** The screen stays on while a video plays, full size or mini. */
@Composable
private fun KeepScreenOn(activity: Activity?, on: Boolean) {
    activity ?: return
    DisposableEffect(activity, on) {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { if (on) activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}
