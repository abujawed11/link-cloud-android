package com.linkcloud.player.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.ui.common.formatDuration
import com.linkcloud.player.ui.common.formatSize
import com.linkcloud.player.ui.downloads.DownloadBadge
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.PlaceholderBottom
import com.linkcloud.player.ui.theme.PlaceholderTop
import com.linkcloud.player.ui.theme.RemainingText
import com.linkcloud.player.ui.theme.Surface
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary

internal val CardShape = RoundedCornerShape(6.dp)

/** "2022 · 1080p · 2h 10m · 4.2 GB" (the Windows card's MetaLine). */
fun LibraryCard.metaLine(withSize: Boolean = true): String = listOfNotNull(
    year?.toString(),
    quality,
    durationMs.takeIf { it > 0 }?.let(::formatDuration),
    if (withSize) formatSize(file.sizeBytes) else null,
).joinToString("  ·  ")

val LibraryCard.remainingLabel: String?
    get() = if (isResumable && durationMs > 0) "${formatDuration(remainingMs)} left" else null

/**
 * The server's thumbnail over a dark gradient. Without a thumbnail the
 * placeholder shows a film icon and, if [showTitle], the title (as on Windows).
 */
@Composable
fun Thumbnail(card: LibraryCard, modifier: Modifier = Modifier, showTitle: Boolean = true, iconSize: Dp = 40.dp) {
    Box(
        modifier.background(Brush.linearGradient(listOf(PlaceholderTop, PlaceholderBottom))),
        contentAlignment = Alignment.Center,
    ) {
        if (card.thumbnailUrl == null) {
            Icon(Icons.Default.Movie, contentDescription = null, tint = Color.White.copy(alpha = 0.13f), modifier = Modifier.size(iconSize))
            if (showTitle) {
                Text(
                    card.title,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(12.dp),
                )
            }
        } else {
            AsyncImage(
                model = card.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Thin red bar along the bottom edge of a thumbnail. */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 3.dp, rounded: Boolean = false) {
    val shape = if (rounded) RoundedCornerShape(height / 2) else RoundedCornerShape(0.dp)
    Box(modifier.fillMaxWidth().height(height).clip(shape).background(Color(0x80808080))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(Accent))
    }
}

@Composable
internal fun DurationBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@Composable
internal fun WatchedBadge(modifier: Modifier = Modifier) {
    Box(
        modifier.size(22.dp).background(Color.Black.copy(alpha = 0.8f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Check, contentDescription = "Watched", tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun PlayCircle(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

/** A video in the "My Library" grid or the My List row (the Windows CardTemplate). */
@Composable
fun VideoCard(card: LibraryCard, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    Column(modifier.clip(CardShape).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape)) {
            Thumbnail(card, Modifier.fillMaxSize())
            card.durationMs.takeIf { it > 0 }?.let {
                DurationBadge(formatDuration(it), Modifier.align(Alignment.BottomEnd).padding(6.dp))
            }
            if (card.isWatched) WatchedBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
            DownloadBadge(card.id, Modifier.align(Alignment.TopStart).padding(6.dp))
            if (card.isResumable) {
                ProgressBar(
                    card.progressFraction,
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 4.dp),
                    rounded = true,
                )
            }
        }
        Text(
            card.displayTitle,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp),
        )
        val meta = card.metaLine(withSize = false).ifEmpty { formatSize(card.file.sizeBytes) }
        Text(
            meta,
            fontSize = 12.sp,
            color = TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
        )
        card.remainingLabel?.let {
            Text(it, fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(horizontal = 2.dp))
        }
        Spacer(Modifier.height(6.dp))
    }
}

/**
 * A Continue Watching tile (the Windows ContinueCardTemplate): a landscape
 * strip, thumbnail on the left with a play button and the progress along its
 * bottom, title and time left on the right. On a phone the tiles are stacked
 * full width (no half-visible tile at the screen edge).
 */
@Composable
fun ContinueTile(card: LibraryCard, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    Row(
        modifier
            .height(88.dp)
            .clip(CardShape)
            .background(Surface)
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.15f)), CardShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(156.dp).fillMaxHeight()) {
            Thumbnail(card, Modifier.fillMaxSize(), showTitle = false, iconSize = 28.dp)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.2f)))
            PlayCircle(34.dp, Modifier.align(Alignment.Center))
            DownloadBadge(card.id, Modifier.align(Alignment.TopStart).padding(5.dp))
            ProgressBar(card.progressFraction, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                card.displayTitle,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            card.remainingLabel?.let {
                Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RemainingText, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/**
 * The big full-width picture at the top (the Windows hero), drawn edge to
 * edge and under the status bar. [topInset] keeps the text clear of the top bar.
 */
@Composable
fun Hero(card: LibraryCard, onPlay: () -> Unit, onStartOver: () -> Unit, modifier: Modifier = Modifier, topInset: Dp = 0.dp) {
    val resumable = card.isResumable
    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Taller than the 16:9 picture so there is room to fade it out under the
            // text, but capped so a wide (landscape / tablet) screen isn't all hero.
            val imageHeight = (maxWidth * 0.82f).coerceAtMost(460.dp) + topInset
            Box(Modifier.fillMaxWidth().height(imageHeight)) {
                Thumbnail(card, Modifier.fillMaxSize(), showTitle = false, iconSize = 72.dp)
                // Dark at the top (status bar, top bar) and fading into the page at the bottom.
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.55f),
                            0.22f to Color.Transparent,
                            0.4f to Color.Transparent,
                            0.62f to Background.copy(alpha = 0.55f),
                            0.8f to Background.copy(alpha = 0.92f),
                            1f to Background,
                        ),
                    ),
                )
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (resumable) "CONTINUE WATCHING" else "RECENTLY ADDED",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        color = Accent,
                    )
                    Text(
                        card.headline,
                        fontSize = 30.sp,
                        lineHeight = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        card.metaLine(),
                        fontSize = 13.sp,
                        color = Color(0xFFE5E5E5),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    if (card.languages.isNotEmpty()) {
                        Text(
                            "Audio: " + card.languages.joinToString("  ·  "),
                            fontSize = 12.sp,
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (resumable) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp).width(280.dp)) {
                    ProgressBar(card.progressFraction, Modifier.weight(1f), height = 4.dp, rounded = true)
                    card.remainingLabel?.let { Text(it, fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(start = 10.dp)) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 14.dp)) {
                Button(
                    onClick = onPlay,
                    shape = RoundedCornerShape(5.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (resumable) "Resume" else "Play", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                if (resumable) {
                    Button(
                        onClick = onStartOver,
                        shape = RoundedCornerShape(5.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x996D6D6E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start over", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
