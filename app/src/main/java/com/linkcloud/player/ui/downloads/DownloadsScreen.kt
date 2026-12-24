package com.linkcloud.player.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.linkcloud.player.data.download.Download
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.ui.common.formatDuration
import com.linkcloud.player.ui.common.formatSize
import com.linkcloud.player.ui.home.ProgressBar
import com.linkcloud.player.ui.home.Thumbnail
import com.linkcloud.player.ui.home.remainingLabel
import com.linkcloud.player.ui.player.LocalMiniPlayerInset
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary

/** Videos on this phone and on their way to it (PLAN.md section 9). Works without a connection. */
@Composable
fun DownloadsScreen(onBack: () -> Unit, onPlay: (LibraryCard) -> Unit, vm: DownloadsViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<DownloadRow?>(null) }
    // The mini player, while it is open, counts as part of the bottom edge.
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerInset.current

    Column(Modifier.fillMaxSize().background(Background)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text("Downloads", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 8.dp, bottom = navBar + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "wifi") { WifiOnlyRow(ui.wifiOnly, vm::setWifiOnly) }
            if (ui.loaded && ui.active.isEmpty() && ui.finished.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Nothing downloaded yet.\nLong-press a video and choose Download to watch it without a connection.",
                        color = TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
            }
            if (ui.active.isNotEmpty()) item(key = "active-title") { ListTitle("Downloading") }
            items(ui.active, key = { it.download.id }) { row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActiveInfo(row, ui, Modifier.weight(1f))
                    when (row.download.status) {
                        DownloadStatus.Paused -> RowButton(Icons.Default.PlayArrow, "Go on") { vm.resume(row.download.id) }
                        DownloadStatus.Failed -> RowButton(Icons.Default.Refresh, "Retry") { vm.resume(row.download.id) }
                        else -> RowButton(Icons.Default.Pause, "Pause") { vm.pause(row.download.id) }
                    }
                    RowButton(Icons.Default.Close, "Cancel download") { removing = row }
                }
            }
            if (ui.finished.isNotEmpty()) {
                item(key = "finished-title") { ListTitle("On this phone  ·  ${formatSize(ui.finishedBytes)}") }
            }
            items(ui.finished, key = { it.download.id }) { row ->
                Row(
                    Modifier.clip(RoundedCornerShape(6.dp)).clickable { onPlay(row.card) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RowThumbnail(row.card)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        RowTitle(row.card)
                        Text(
                            listOfNotNull(formatSize(row.download.received), row.card.remainingLabel).joinToString("  ·  "),
                            fontSize = 12.sp,
                            color = TextMuted,
                        )
                    }
                    RowButton(Icons.Default.Delete, "Delete download") { removing = row }
                }
            }
        }
    }

    removing?.let { row ->
        val done = row.download.status == DownloadStatus.Completed
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(if (done) "Delete download?" else "Cancel download?") },
            text = {
                Text(
                    if (done) "\"${row.card.displayTitle}\" is removed from this phone. It stays in your library."
                    else "What was downloaded of \"${row.card.displayTitle}\" so far is deleted.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    vm.remove(row.download.id)
                }) { Text(if (done) "Delete" else "Cancel download", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep", color = TextSecondary) } },
        )
    }
}

@Composable
private fun WifiOnlyRow(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Download on Wi-Fi only", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Text("Turn off to use mobile data too.", fontSize = 12.sp, color = TextMuted)
        }
        Switch(checked = on, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = Accent))
    }
}

@Composable
private fun ActiveInfo(row: DownloadRow, ui: DownloadsUi, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        RowThumbnail(row.card)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            RowTitle(row.card)
            ProgressBar(row.download.fraction, Modifier.padding(vertical = 5.dp), rounded = true)
            Text(
                statusText(row.download, ui),
                fontSize = 12.sp,
                color = if (row.download.status == DownloadStatus.Failed) Danger else TextSecondary,
            )
        }
    }
}

private fun statusText(download: Download, ui: DownloadsUi): String {
    val size = if (download.total > 0) "${formatSize(download.received)} of ${formatSize(download.total)}" else formatSize(download.received)
    return when (download.status) {
        DownloadStatus.Downloading -> listOfNotNull(
            size,
            if (download.bytesPerSecond > 0) "${formatSize(download.bytesPerSecond)}/s" else "Connecting…",
            download.secondsLeft?.let { "${formatDuration(it * 1000)} left" },
        ).joinToString("  ·  ")
        DownloadStatus.Queued -> when {
            ui.running -> "Waiting its turn"
            ui.wifiOnly -> "Waiting for Wi-Fi"
            else -> "Waiting for a connection"
        }
        DownloadStatus.Paused -> "Paused  ·  $size"
        DownloadStatus.Failed -> download.error ?: "Failed"
        DownloadStatus.Completed -> size
    }
}

@Composable
private fun ListTitle(text: String) {
    Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TextPrimary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun RowThumbnail(card: LibraryCard) {
    Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp))) {
        Thumbnail(card, Modifier.fillMaxSize(), showTitle = false, iconSize = 24.dp)
        if (card.isResumable) ProgressBar(card.progressFraction, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun RowTitle(card: LibraryCard) {
    Text(
        card.displayTitle,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RowButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = Color.White) }
}
