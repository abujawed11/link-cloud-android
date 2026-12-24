package com.linkcloud.player.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.player.StoryboardPreview
import com.linkcloud.player.ui.common.formatTime
import com.linkcloud.player.ui.theme.Accent

/**
 * The controls over the video: back and title at the top, ⟲10 / play / 10⟳
 * in the middle, the seek bar and labelled buttons (speed, audio &
 * subtitles, aspect, lock, more) at the bottom.
 *
 * On the video's page ([page]) the picture is small: the title is under the
 * video, and the main settings are icons at the top.
 */
@Composable
fun PlayerControls(
    ui: PlayerUi,
    /** The loading spinner is on screen (it takes the centre). */
    spinnerShown: Boolean,
    showRemaining: Boolean,
    page: Boolean,
    onBack: () -> Unit,
    /** Full screen, or from full screen back to the page. */
    onFullscreen: () -> Unit,
    onMinimize: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkip: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onScrubbing: () -> Unit,
    onToggleRemaining: () -> Unit,
    onRotate: () -> Unit,
    onLock: () -> Unit,
    onOpenSheet: (PlayerSheet) -> Unit,
    preview: StoryboardPreview? = null,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.7f),
                    0.25f to Color.Black.copy(alpha = 0.2f),
                    0.65f to Color.Black.copy(alpha = 0.2f),
                    1f to Color.Black.copy(alpha = 0.8f),
                ),
            )
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        // ───── Top: back, title, mini player, rotate ─────
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            if (page) {
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onOpenSheet(PlayerSheet.Tracks) }) {
                    Icon(Icons.Default.Subtitles, contentDescription = "Audio & Subtitles", tint = Color.White)
                }
                IconButton(onClick = { onOpenSheet(PlayerSheet.Speed) }) {
                    Icon(Icons.Default.Speed, contentDescription = "Speed", tint = Color.White)
                }
                IconButton(onClick = { onOpenSheet(PlayerSheet.More) }) {
                    Icon(Icons.Default.MoreHoriz, contentDescription = "More", tint = Color.White)
                }
            } else Text(
                ui.title,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            IconButton(onClick = onMinimize) {
                Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Mini player", tint = Color.White)
            }
            if (!page) IconButton(onClick = onRotate) {
                Icon(Icons.Default.ScreenRotation, contentDescription = "Rotate", tint = Color.White)
            }
        }

        // ───── Centre: ⟲10, play / pause, 10⟳ (hidden while the spinner shows) ─────
        if (!spinnerShown) {
            Row(
                Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton(Icons.Default.Replay10, "Back 10 seconds", size = 52, iconSize = 34) { onSkip(-10_000) }
                RoundButton(
                    when {
                        ui.vlc.ended -> Icons.Default.Replay
                        ui.playingOrHeld -> Icons.Default.Pause
                        else -> Icons.Default.PlayArrow
                    },
                    if (ui.playingOrHeld) "Pause" else "Play",
                    size = 72,
                    iconSize = 48,
                    filled = true,
                    onClick = onTogglePlay,
                )
                RoundButton(Icons.Default.Forward10, "Forward 10 seconds", size = 52, iconSize = 34) { onSkip(10_000) }
            }
        }

        // ───── Bottom: seek bar + buttons ─────
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) { SeekBar(ui, showRemaining, onSeek, onScrubbing, onToggleRemaining, preview) }
                IconButton(onClick = onFullscreen, modifier = Modifier.size(36.dp)) {
                    Icon(
                        if (page) Icons.Default.Fullscreen else Icons.Default.FullscreenExit,
                        contentDescription = if (page) "Full screen" else "Leave full screen",
                        tint = Color.White,
                    )
                }
            }
            if (!page) BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Upright phone: icon over a short label; wider: icon and label side by side.
                val compact = maxWidth < 560.dp
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val rate = formatRate(ui.settings.rate)
                    LabelButton(Icons.Default.Speed, if (compact) rate else "Speed ($rate)", compact) { onOpenSheet(PlayerSheet.Speed) }
                    LabelButton(Icons.Default.Subtitles, if (compact) "Audio" else "Audio & Subtitles", compact) {
                        onOpenSheet(PlayerSheet.Tracks)
                    }
                    LabelButton(
                        Icons.Default.AspectRatio,
                        if (compact) "Aspect" else ui.settings.scale.label.substringBefore(" ("),
                        compact,
                    ) { onOpenSheet(PlayerSheet.Aspect) }
                    LabelButton(Icons.Default.Lock, "Lock", compact, onClick = onLock)
                    LabelButton(Icons.Default.MoreHoriz, "More", compact) { onOpenSheet(PlayerSheet.More) }
                }
            }
        }
    }
}

fun formatRate(rate: Float): String =
    if (rate == rate.toInt().toFloat()) "${rate.toInt()}x" else "${rate}x"

@Composable
private fun SeekBar(
    ui: PlayerUi,
    showRemaining: Boolean,
    onSeek: (Long) -> Unit,
    onScrubbing: () -> Unit,
    onToggleRemaining: () -> Unit,
    preview: StoryboardPreview?,
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val length = ui.vlc.lengthMs
    val time = ui.vlc.timeMs
    val fraction = dragFraction ?: if (length > 0) (time.toFloat() / length).coerceIn(0f, 1f) else 0f
    val shownTime = dragFraction?.let { (it * length).toLong() } ?: time

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // While dragging: the picture at that point (when the video has a
        // storyboard), following the finger, with the time under it.
        dragFraction?.let { f ->
            val pictures = preview
            val tile = pictures?.tileSize
            if (pictures != null && tile != null) {
                val boxWidth = 176.dp
                val boxHeight = boxWidth * tile.height.toFloat() / tile.width.toFloat()
                // Centred over the thumb (the track starts after the 64 dp time label), kept on screen.
                val trackWidth = maxWidth - 64.dp - 72.dp
                val x = (64.dp + trackWidth * f - boxWidth / 2).coerceIn(0.dp, (maxWidth - boxWidth).coerceAtLeast(0.dp))
                Column(Modifier.padding(start = x, bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val frame = pictures.frameAt(shownTime)
                    Canvas(
                        Modifier
                            .width(boxWidth)
                            .height(boxHeight)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.6f))
                            .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(6.dp)),
                    ) {
                        if (frame != null) {
                            drawImage(
                                frame.sheet,
                                srcOffset = frame.offset,
                                srcSize = frame.size,
                                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                                filterQuality = FilterQuality.Low,
                            )
                        }
                    }
                    Text(
                        formatTime(shownTime),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            } else {
                // No storyboard: the time being dragged to, big, above the bar.
                Text(
                    formatTime(shownTime),
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(shownTime), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(64.dp))
        SeekTrack(
            fraction = fraction,
            cached = ui.stream.cached,
            dragging = dragFraction != null,
            enabled = length > 0,
            onDrag = {
                dragFraction = it
                onScrubbing()
            },
            onDragEnd = {
                dragFraction?.let { onSeek((it * length).toLong()) }
                dragFraction = null
            },
            modifier = Modifier.weight(1f).height(36.dp),
        )
        Text(
            if (showRemaining && length > 0) "−" + formatTime((length - shownTime).coerceAtLeast(0)) else formatTime(length),
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier
                .width(72.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable(onClick = onToggleRemaining)
                .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

/**
 * The seek bar's track: played part in red, what the prefetch proxy has
 * downloaded in light grey (exact ranges, like the Windows app), the rest
 * dim. Tap or drag anywhere on it.
 */
@Composable
private fun SeekTrack(
    fraction: Float,
    cached: List<ClosedFloatingPointRange<Float>>,
    dragging: Boolean,
    enabled: Boolean,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val drag by rememberUpdatedState(onDrag)
    val dragEnd by rememberUpdatedState(onDragEnd)
    Canvas(
        modifier.pointerInput(enabled) {
            if (!enabled) return@pointerInput
            val pad = THUMB_DRAG_RADIUS.toPx()
            fun fractionAt(x: Float) = ((x - pad) / (size.width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                drag(fractionAt(down.position.x))
                do {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.pressed) {
                        drag(fractionAt(change.position.x))
                        change.consume()
                    }
                } while (change.pressed)
                dragEnd()
            }
        },
    ) {
        val pad = THUMB_DRAG_RADIUS.toPx()
        val width = size.width - 2 * pad
        val centerY = size.height / 2
        val height = (if (dragging) 6.dp else 4.dp).toPx()
        fun bar(from: Float, to: Float, color: Color) {
            if (to <= from) return
            drawRoundRect(
                color = color,
                topLeft = Offset(pad + from * width, centerY - height / 2),
                size = Size((to - from) * width, height),
                cornerRadius = CornerRadius(height / 2),
            )
        }
        bar(0f, 1f, Color.White.copy(alpha = 0.25f))
        cached.forEach { bar(it.start.coerceIn(0f, 1f), it.endInclusive.coerceIn(0f, 1f), Color.White.copy(alpha = 0.55f)) }
        bar(0f, fraction, Accent)
        if (enabled) {
            drawCircle(
                Accent,
                radius = (if (dragging) THUMB_DRAG_RADIUS else 7.dp).toPx(),
                center = Offset(pad + fraction * width, centerY),
            )
        }
    }
}

private val THUMB_DRAG_RADIUS = 9.dp

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    size: Int,
    iconSize: Int,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(if (filled) Color.Black.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(iconSize.dp))
    }
}

@Composable
private fun LabelButton(icon: ImageVector, label: String, compact: Boolean, onClick: () -> Unit) {
    val modifier = Modifier
        .clip(RoundedCornerShape(6.dp))
        .clickable(onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 6.dp)
    if (compact) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, color = Color.White, fontSize = 13.sp, maxLines = 1)
        }
    }
}
