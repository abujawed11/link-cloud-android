package com.linkcloud.player.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.ui.downloads.LocalDownloads
import com.linkcloud.player.ui.downloads.rememberDownloadStarter
import com.linkcloud.player.ui.home.ContinueTile
import com.linkcloud.player.ui.home.DetailsSheet
import com.linkcloud.player.ui.home.EpisodeRow
import com.linkcloud.player.ui.home.HomeEvent
import com.linkcloud.player.ui.home.SeasonTab
import com.linkcloud.player.ui.home.ShareDialog
import com.linkcloud.player.ui.home.metaLine
import com.linkcloud.player.ui.home.openShareSheet
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/**
 * Under the video on its page: title and details, My List / Share / Details,
 * then the show's next episode and seasons, or other videos to go on with.
 *
 * @param title shown until the library has loaded.
 */
@Composable
fun PlayerPage(
    title: String,
    snackbar: SnackbarHostState,
    onPlay: (LibraryCard) -> Unit,
    modifier: Modifier = Modifier,
    vm: PlayerPageViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shares by vm.shares.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val startDownload = rememberDownloadStarter()
    var showDetails by remember { mutableStateOf(false) }
    var showShare by remember { mutableStateOf(false) }
    var pickedSeason by rememberSaveable { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                is HomeEvent.Message -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(event.text)
                }
                is HomeEvent.Share -> context.openShareSheet(event)
            }
        }
    }

    val card = ui.card
    val show = ui.show
    val season = pickedSeason?.takeIf { show != null && it in show.seasons } ?: card?.episode?.seasonNumber ?: 1

    Box(modifier.fillMaxSize().background(Background)) {
        LazyColumn(contentPadding = PaddingValues(bottom = navBar + 24.dp), modifier = Modifier.fillMaxSize()) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp)) {
                    Text(
                        card?.headline ?: title,
                        fontSize = 20.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    card?.episode?.title?.let {
                        Text(it, fontSize = 15.sp, color = TextPrimary, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (card != null) {
                        Text(card.metaLine(), fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
                        if (card.languages.isNotEmpty()) {
                            Text(
                                "Audio: " + card.languages.joinToString("  ·  "),
                                fontSize = 12.sp,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                            PageButton(if (card.isFavorite) Icons.Default.Check else Icons.Default.Add, "My List") { vm.toggleFavorite(card) }
                            DownloadButton(LocalDownloads.current[card.id]) { startDownload { vm.download(card) } }
                            PageButton(Icons.Default.Share, "Share") { showShare = true }
                            PageButton(Icons.Default.Info, "Details") {
                                vm.loadShares()
                                showDetails = true
                            }
                        }
                    }
                }
            }

            ui.next?.let { next ->
                item(key = "next") {
                    Column(Modifier.padding(horizontal = 10.dp)) {
                        PageTitle("Next episode", Modifier.padding(horizontal = 6.dp))
                        EpisodeRow(next, onClick = { onPlay(next) })
                    }
                }
            }
            if (show != null) {
                item(key = "episodes-title") { PageTitle(show.name, Modifier.padding(horizontal = 16.dp)) }
                if (show.seasons.size > 1) {
                    item(key = "seasons") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        ) {
                            items(show.seasons, key = { it }) { number ->
                                SeasonTab("Season $number", selected = number == season, onClick = { pickedSeason = number })
                            }
                        }
                    }
                }
                items(show.season(season), key = { it.id }) { episode ->
                    val playing = episode.id == card?.id
                    Box(Modifier.padding(horizontal = 10.dp)) {
                        EpisodeRow(episode, onClick = { if (!playing) onPlay(episode) }, nowPlaying = playing)
                    }
                }
            }

            if (ui.more.isNotEmpty()) {
                item(key = "more-title") { PageTitle(ui.moreTitle, Modifier.padding(horizontal = 16.dp)) }
                items(ui.more, key = { it.id }) { other ->
                    ContinueTile(
                        other,
                        onClick = { onPlay(other) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    )
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = navBar))
    }

    if (card != null && showDetails) {
        DetailsSheet(
            card = card,
            shares = shares,
            onRevoke = vm::revokeShare,
            onShare = { showShare = true },
            onDismiss = { showDetails = false },
        )
    }
    if (card != null && showShare) {
        ShareDialog(
            card,
            onCreate = { seconds, download -> vm.createShare(card, seconds, download) },
            onDismiss = { showShare = false },
        )
    }
}

@Composable
private fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = 18.dp, bottom = 8.dp),
    )
}

/** Once started it only says how it stands: the Downloads screen has the rest. */
@Composable
private fun DownloadButton(status: DownloadStatus?, onDownload: () -> Unit) = when (status) {
    DownloadStatus.Completed -> PageButton(Icons.Default.DownloadDone, "Downloaded") { }
    DownloadStatus.Queued, DownloadStatus.Downloading -> PageButton(Icons.Default.Downloading, "Downloading") { }
    DownloadStatus.Paused, DownloadStatus.Failed, null -> PageButton(Icons.Default.Download, "Download", onDownload)
}

@Composable
private fun PageButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(24.dp))
        Text(label, fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
    }
}
