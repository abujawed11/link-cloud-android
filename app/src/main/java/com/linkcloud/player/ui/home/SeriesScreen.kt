package com.linkcloud.player.ui.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.SeriesCard
import com.linkcloud.player.ui.common.formatDuration
import com.linkcloud.player.ui.common.formatSize
import com.linkcloud.player.ui.downloads.DownloadBadge
import com.linkcloud.player.ui.downloads.LocalDownloads
import com.linkcloud.player.ui.player.LocalMiniPlayerInset
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.RemainingText
import com.linkcloud.player.ui.theme.SurfaceVariant
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary

// Shows: the card in the "My Library" grid, the show's page with its seasons
// and episodes, and the show's long-press menu (the Windows app's
// LibraryView.Series.cs, laid out for a phone).

private fun episodesLabel(count: Int): String = if (count == 1) "1 episode" else "$count episodes"

/** "2018 · Season 1 · 3 episodes · 4.2 GB" or "… · 2 seasons · 14 episodes · …". */
private fun SeriesCard.metaLine(withSize: Boolean = true): String = listOfNotNull(
    year?.toString(),
    if (seasons.size == 1) "Season ${seasons[0]}" else "${seasons.size} seasons",
    episodesLabel(episodes.size),
    if (withSize) formatSize(sizeBytes) else null,
).joinToString("  ·  ")

/** Where you are in the show; null before the first episode. */
private val SeriesCard.statusLine: String?
    get() {
        val code = nextUp.episode?.code.orEmpty()
        return when {
            nextUp.isResumable -> listOfNotNull("Resume $code", nextUp.remainingLabel).joinToString("  ·  ")
            isWatched -> "All watched"
            watchedCount > 0 -> "$watchedCount of ${episodes.size} watched  ·  Next: $code"
            else -> null
        }
    }

/** "Resume S1 E3" / "Play S1 E4". */
private val SeriesCard.playLabel: String
    get() = (if (nextUp.isResumable) "Resume " else "Play ") + nextUp.episode?.code.orEmpty()

/** A show in the "My Library" grid: like [VideoCard], with an episode count instead of a length. */
@Composable
fun ShowCard(show: SeriesCard, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clip(CardShape).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape)) {
            Thumbnail(show.poster, Modifier.fillMaxSize())
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(Accent, RoundedCornerShape(3.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text(episodesLabel(show.episodes.size), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            if (show.isWatched) WatchedBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
            if (show.nextUp.isResumable) {
                ProgressBar(
                    show.nextUp.progressFraction,
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 4.dp),
                    rounded = true,
                )
            }
        }
        Text(
            show.name,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp),
        )
        Text(
            if (show.seasons.size == 1) "Season ${show.seasons[0]}" else "${show.seasons.size} seasons",
            fontSize = 12.sp,
            color = TextMuted,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
        )
        show.statusLine?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** One show: picture, Resume / Play, a tab per season and the episodes of the open one. */
@Composable
fun SeriesPage(
    show: SeriesCard,
    season: Int,
    onSeason: (Int) -> Unit,
    selection: Set<Int>,
    onBack: () -> Unit,
    onPlay: () -> Unit,
    onStartOver: () -> Unit,
    onMore: () -> Unit,
    onEpisodeClick: (LibraryCard) -> Unit,
    onEpisodeLongClick: (LibraryCard) -> Unit,
) {
    val listState = rememberLazyListState()
    val scrolled by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val barAlpha by animateFloatAsState(if (scrolled) 1f else 0f, label = "seriesBar")
    // The mini player, while it is open, counts as part of the bottom edge.
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerInset.current
    val episodes = show.season(season)

    Box(Modifier.fillMaxSize().background(Background)) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = navBar + 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "header") { SeriesHeader(show, onPlay, onStartOver) }
            if (show.seasons.size > 1) {
                item(key = "seasons") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp),
                    ) {
                        items(show.seasons, key = { it }) { number ->
                            SeasonTab("Season $number", selected = number == season, onClick = { onSeason(number) })
                        }
                    }
                }
            }
            item(key = "episodes-title") {
                Text(
                    if (show.seasons.size > 1) episodesLabel(episodes.size) else "Episodes",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
                )
            }
            items(episodes, key = { it.id }) { card ->
                Box(Modifier.padding(horizontal = 10.dp)) {
                    Selectable(card.id in selection) {
                        EpisodeRow(card, onClick = { onEpisodeClick(card) }, onLongClick = { onEpisodeLongClick(card) })
                    }
                }
            }
        }

        // Back and "more" float over the picture; the show's name joins them once it has scrolled away.
        Box(Modifier.fillMaxWidth().background(Background.copy(alpha = barAlpha)).statusBarsPadding().height(56.dp)) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to the library", tint = Color.White)
                }
                Text(
                    show.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = barAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onMore) { Icon(Icons.Default.MoreVert, contentDescription = "Series actions", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun SeriesHeader(show: SeriesCard, onPlay: () -> Unit, onStartOver: () -> Unit) {
    val next = show.nextUp
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Capped so a wide (landscape / tablet) screen isn't all picture.
            Box(Modifier.fillMaxWidth().height((maxWidth * 0.75f).coerceAtMost(400.dp))) {
                Thumbnail(show.poster, Modifier.fillMaxSize(), showTitle = false, iconSize = 72.dp)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.6f),
                            0.3f to Color.Transparent,
                            0.5f to Color.Transparent,
                            1f to Background,
                        ),
                    ),
                )
                Text(
                    show.name,
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(show.metaLine(), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 6.dp))
            show.statusLine?.let { Text(it, fontSize = 13.sp, color = RemainingText, modifier = Modifier.padding(top = 4.dp)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 14.dp)) {
                Button(
                    onClick = onPlay,
                    shape = RoundedCornerShape(5.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(show.playLabel, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                if (next.isResumable) {
                    Button(
                        onClick = onStartOver,
                        shape = RoundedCornerShape(5.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x996D6D6E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start over", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SeasonTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Color.Black else TextSecondary,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Color.White else SurfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
    )
}

/** @param nowPlaying marks the episode the player is showing. */
@Composable
internal fun EpisodeRow(card: LibraryCard, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, nowPlaying: Boolean = false) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(if (nowPlaying) SurfaceVariant else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(136.dp).aspectRatio(16f / 9f).clip(CardShape)) {
            Thumbnail(card, Modifier.fillMaxSize(), showTitle = false, iconSize = 28.dp)
            card.durationMs.takeIf { it > 0 }?.let {
                DurationBadge(formatDuration(it), Modifier.align(Alignment.BottomEnd).padding(5.dp))
            }
            if (card.isWatched) WatchedBadge(Modifier.align(Alignment.TopEnd).padding(5.dp))
            DownloadBadge(card.id, Modifier.align(Alignment.TopStart).padding(5.dp))
            if (card.isResumable) ProgressBar(card.progressFraction, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                card.episode?.heading ?: card.title,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    card.quality,
                    formatSize(card.file.sizeBytes),
                    card.languages.takeIf { it.isNotEmpty() }?.joinToString(", "),
                ).joinToString("  ·  "),
                fontSize = 12.sp,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
            val status = if (nowPlaying) "Now playing" else card.remainingLabel
            status?.let {
                Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = RemainingText, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/** What a long-press on a show can do; everything but playing acts on all its episodes. */
class SeriesActions(
    val play: () -> Unit,
    val playFromStart: () -> Unit,
    /** null when the show's page is already open. */
    val open: (() -> Unit)?,
    val setFavorite: (Boolean) -> Unit,
    val setWatched: (Boolean) -> Unit,
    /** The episodes that aren't downloaded yet. */
    val download: () -> Unit,
    val select: () -> Unit,
    val rename: () -> Unit,
    val ungroup: () -> Unit,
    val delete: () -> Unit,
)

/** Every row closes the sheet first. */
@Composable
fun SeriesActionsSheet(show: SeriesCard, actions: SeriesActions, onDismiss: () -> Unit) {
    fun close(then: () -> Unit): () -> Unit = {
        onDismiss()
        then()
    }
    val next = show.nextUp
    AppSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
            Text(show.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(show.metaLine(), fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(top = 2.dp))
        }
        HorizontalDivider()
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ActionRow(Icons.Default.PlayArrow, show.playLabel, onClick = close(actions.play))
            if (next.isResumable) {
                ActionRow(
                    Icons.Default.Replay,
                    "Play ${next.episode?.code.orEmpty()} from beginning",
                    onClick = close(actions.playFromStart),
                )
            }
            actions.open?.let { ActionRow(Icons.Default.VideoLibrary, "Open series", onClick = close(it)) }
            if (show.isFavorite) {
                ActionRow(Icons.Default.Check, "Remove all episodes from My List", onClick = close { actions.setFavorite(false) })
            } else {
                ActionRow(Icons.Default.Add, "Add all episodes to My List", onClick = close { actions.setFavorite(true) })
            }
            if (show.isWatched) {
                ActionRow(Icons.Default.VisibilityOff, "Mark series as unwatched", onClick = close { actions.setWatched(false) })
            } else {
                ActionRow(Icons.Default.Visibility, "Mark series as watched", onClick = close { actions.setWatched(true) })
            }
            val downloads = LocalDownloads.current
            val missing = show.episodes.count { downloads[it.id] != DownloadStatus.Completed }
            if (missing > 0) {
                ActionRow(
                    Icons.Default.Download,
                    if (missing == show.episodes.size) "Download all (${episodesLabel(missing)})" else "Download the other ${episodesLabel(missing)}",
                    onClick = close(actions.download),
                )
            }
            ActionRow(Icons.Default.Edit, "Rename series", onClick = close(actions.rename))
            ActionRow(Icons.Default.Close, "Ungroup (show as separate videos)", onClick = close(actions.ungroup))
            ActionRow(Icons.Default.CheckCircleOutline, "Select all episodes", onClick = close(actions.select))
            ActionRow(
                Icons.Default.Delete,
                "Delete series (${episodesLabel(show.episodes.size)})",
                color = Danger,
                onClick = close(actions.delete),
            )
        }
    }
}
