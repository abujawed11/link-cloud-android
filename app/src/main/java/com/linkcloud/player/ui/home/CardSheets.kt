package com.linkcloud.player.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.data.api.ShareLink
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.Dates
import com.linkcloud.player.data.library.LanguageNames
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.ui.common.formatDuration
import com.linkcloud.player.ui.common.formatSize
import com.linkcloud.player.ui.downloads.LocalDownloads
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.Surface
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToLong

/** What a long-press on a card can do (PLAN.md section 7). */
class CardActions(
    val play: () -> Unit,
    val playFromStart: () -> Unit,
    val toggleFavorite: () -> Unit,
    val setWatched: (Boolean) -> Unit,
    val removeFromContinue: () -> Unit,
    val download: () -> Unit,
    /** Cancels it, or deletes the finished download. */
    val removeDownload: () -> Unit,
    val share: () -> Unit,
    val details: () -> Unit,
    val rename: () -> Unit,
    val delete: () -> Unit,
    val select: () -> Unit,
    /** Opens the episode's show; null when it isn't an episode or its show is already open. */
    val openSeries: (() -> Unit)? = null,
    /** "Add to a series" / "Edit episode info" (videos only). */
    val editEpisode: () -> Unit,
    val removeFromSeries: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded), // opens fully, no half-open stop
        ),
        containerColor = Surface,
        contentColor = TextPrimary,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) { content() }
    }
}

/** Thumbnail, title and size/length line at the top of a sheet. */
@Composable
private fun SheetHeader(card: LibraryCard) {
    Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp))) {
            Thumbnail(card, Modifier.fillMaxSize(), showTitle = false, iconSize = 24.dp)
            if (card.isResumable) ProgressBar(card.progressFraction, Modifier.align(Alignment.BottomCenter))
        }
        Column(Modifier.padding(start = 14.dp)) {
            Text(
                card.displayTitle,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(card.metaLine(), fontSize = 12.sp, color = TextSecondary, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun ActionRow(icon: ImageVector, label: String, color: Color = TextPrimary, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (color == TextPrimary) TextSecondary else color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, fontSize = 15.sp, color = color)
    }
}

/** Long-press on a card. Every row closes the sheet first. */
@Composable
fun CardActionsSheet(card: LibraryCard, actions: CardActions, onDismiss: () -> Unit) {
    fun close(then: () -> Unit): () -> Unit = {
        onDismiss()
        then()
    }
    AppSheet(onDismiss) {
        SheetHeader(card)
        HorizontalDivider()
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (card.file.isPlayable) {
                if (card.isResumable) {
                    ActionRow(Icons.Default.PlayArrow, "Resume", onClick = close(actions.play))
                    ActionRow(Icons.Default.Replay, "Play from beginning", onClick = close(actions.playFromStart))
                } else {
                    ActionRow(Icons.Default.PlayArrow, "Play", onClick = close(actions.playFromStart))
                }
            }
            actions.openSeries?.let {
                ActionRow(Icons.Default.VideoLibrary, "Go to ${card.episode?.series ?: "series"}", onClick = close(it))
            }
            if (card.isFavorite) ActionRow(Icons.Default.Check, "Remove from My List", onClick = close(actions.toggleFavorite))
            else ActionRow(Icons.Default.Add, "Add to My List", onClick = close(actions.toggleFavorite))
            if (card.isWatched) ActionRow(Icons.Default.VisibilityOff, "Mark as unwatched", onClick = close { actions.setWatched(false) })
            else ActionRow(Icons.Default.Visibility, "Mark as watched", onClick = close { actions.setWatched(true) })
            if (card.isResumable) {
                ActionRow(Icons.Default.RemoveCircleOutline, "Remove from Continue Watching", onClick = close(actions.removeFromContinue))
            }
            when (LocalDownloads.current[card.id]) {
                null -> ActionRow(Icons.Default.Download, "Download", onClick = close(actions.download))
                DownloadStatus.Completed ->
                    ActionRow(Icons.Default.DeleteOutline, "Delete download from this phone", onClick = close(actions.removeDownload))
                DownloadStatus.Queued, DownloadStatus.Downloading ->
                    ActionRow(Icons.Default.Close, "Cancel download", onClick = close(actions.removeDownload))
                DownloadStatus.Paused, DownloadStatus.Failed ->
                    ActionRow(Icons.Default.Download, "Go on downloading", onClick = close(actions.download))
            }
            ActionRow(Icons.Default.Share, "Share link", onClick = close(actions.share))
            ActionRow(Icons.Default.Info, "Details", onClick = close(actions.details))
            ActionRow(Icons.Default.Edit, "Rename", onClick = close(actions.rename))
            if (card.file.isVideo) {
                if (card.episode != null) {
                    ActionRow(Icons.Default.VideoLibrary, "Edit episode info", onClick = close(actions.editEpisode))
                    ActionRow(Icons.Default.Close, "Remove from series", onClick = close(actions.removeFromSeries))
                } else {
                    ActionRow(Icons.Default.VideoLibrary, "Add to a series", onClick = close(actions.editEpisode))
                }
            }
            ActionRow(Icons.Default.CheckCircleOutline, "Select", onClick = close(actions.select))
            ActionRow(Icons.Default.Delete, "Delete", color = Danger, onClick = close(actions.delete))
        }
    }
}

/** Everything the server knows about a file, and its share links (with Revoke). */
@Composable
fun DetailsSheet(
    card: LibraryCard,
    shares: SharesUi,
    onRevoke: (ShareLink) -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val file = card.file
    val info = file.mediaInfo
    AppSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SheetHeader(card)
            HorizontalDivider()
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (file.hasDisplayName || card.title != file.originalName) DetailRow("File name", file.originalName)
                DetailRow("Size", formatSize(file.sizeBytes))
                Dates.parse(file.createdAt)?.let { DetailRow("Added", formatDate(it)) }
                card.durationMs.takeIf { it > 0 }?.let { DetailRow("Length", formatDuration(it)) }
                if (info?.width != null && info.height != null) DetailRow("Resolution", "${info.width} × ${info.height}")
                info?.videoCodec?.let { DetailRow("Video", it.uppercase()) }
                info?.audio?.takeIf { it.isNotEmpty() }?.let { tracks ->
                    DetailRow(
                        "Audio",
                        tracks.joinToString("\n") { t ->
                            listOfNotNull(
                                LanguageNames.fromCode(t.language) ?: t.language,
                                t.codec?.uppercase(),
                                t.channels?.let { channelsLabel(it) },
                            ).joinToString(" · ").ifEmpty { "Unknown" }
                        },
                    )
                }
                info?.subtitles?.takeIf { it.isNotEmpty() }?.let { tracks ->
                    DetailRow(
                        "Subtitles",
                        tracks.map { LanguageNames.fromCode(it.language) ?: it.language ?: "Unknown" }.distinct().joinToString(", "),
                    )
                }
                if (info == null && file.mediaStatus != "ready") {
                    Text(
                        when (file.mediaStatus) {
                            "queued", "processing" -> "The server is still reading this file's details."
                            "failed" -> "The server couldn't read this file's details."
                            else -> "No details yet."
                        },
                        fontSize = 13.sp,
                        color = TextMuted,
                    )
                }
            }
            HorizontalDivider()
            Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Share links", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onShare) {
                    Icon(Icons.Default.Link, contentDescription = null, tint = Accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New link", color = Accent)
                }
            }
            val links = shares.links.takeIf { shares.fileId == card.id }
            when {
                links == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Accent, modifier = Modifier.size(24.dp))
                }
                shares.error != null -> Text(shares.error, fontSize = 13.sp, color = Danger, modifier = Modifier.padding(horizontal = 20.dp))
                links.isEmpty() -> Text(
                    "No active links.",
                    fontSize = 13.sp,
                    color = TextMuted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                else -> links.forEach { link ->
                    Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(shareExpiresLabel(link.expiresAt), fontSize = 14.sp)
                            Text(
                                listOfNotNull(
                                    "${link.hits} ${if (link.hits == 1) "view" else "views"}",
                                    if (link.allowDownload) "download allowed" else "stream only",
                                    Dates.parse(link.createdAt)?.let { "made ${formatDate(it)}" },
                                ).joinToString(" · "),
                                fontSize = 12.sp,
                                color = TextMuted,
                            )
                        }
                        TextButton(onClick = { onRevoke(link) }) { Text("Revoke", color = Danger) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row {
        Text(label, fontSize = 13.sp, color = TextMuted, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 13.sp, color = TextPrimary, modifier = Modifier.weight(1f))
    }
}

private fun channelsLabel(channels: Int): String = when (channels) {
    1 -> "mono"
    2 -> "stereo"
    6 -> "5.1"
    8 -> "7.1"
    else -> "$channels ch"
}

private fun formatDate(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMs))

/** "Expires in 6 days" (the Windows app's ShareLink.ExpiresLabel). */
fun shareExpiresLabel(expiresAt: String?): String {
    val at = Dates.parse(expiresAt) ?: return "Never expires"
    val leftMs = at - System.currentTimeMillis()
    val hours = leftMs / 3_600_000.0
    return when {
        leftMs <= 0 -> "Expired"
        hours >= 48 -> "Expires in ${(hours / 24).roundToLong()} days"
        hours >= 2 -> "Expires in ${hours.roundToLong()} hours"
        else -> "Expires in ${(leftMs / 60_000).coerceAtLeast(1)} min"
    }
}

/** Rename: empty or "Reset" goes back to the original name. */
@Composable
fun RenameDialog(card: LibraryCard, onRename: (String?) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(card.file.displayName ?: card.editableTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(MAX_NAME) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Original: ${card.file.originalName}",
                    fontSize = 12.sp,
                    color = TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onRename(text.trim().ifEmpty { null })
            }) { Text("Save", color = Accent) }
        },
        dismissButton = {
            Row {
                if (card.file.hasDisplayName) {
                    TextButton(onClick = {
                        onDismiss()
                        onRename(null)
                    }) { Text("Reset", color = TextSecondary) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) }
            }
        },
    )
}

private const val MAX_NAME = 200

private val ShareExpiries = listOf(
    "24 hours" to 24 * 3600L,
    "7 days" to 7 * 24 * 3600L,
    "30 days" to 30 * 24 * 3600L,
)

/** New share link: how long it works and whether it allows downloading. */
@Composable
fun ShareDialog(card: LibraryCard, onCreate: (expiresInSeconds: Long, allowDownload: Boolean) -> Unit, onDismiss: () -> Unit) {
    var expiry by rememberSaveable { mutableIntStateOf(1) } // 7 days, the server's default
    var allowDownload by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share link") },
        text = {
            Column {
                Text(
                    "Anyone with the link can watch \"${card.displayTitle}\" without signing in.",
                    fontSize = 13.sp,
                    color = TextSecondary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                ShareExpiries.forEachIndexed { i, (label, _) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = expiry == i, onClick = { expiry = i }, role = Role.RadioButton),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = expiry == i, onClick = null)
                        Text("Works for $label", modifier = Modifier.padding(start = 8.dp))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clickable { allowDownload = !allowDownload },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Allow download", modifier = Modifier.weight(1f))
                    Switch(
                        checked = allowDownload,
                        onCheckedChange = { allowDownload = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onCreate(ShareExpiries[expiry].second, allowDownload)
            }) { Text("Create & share", color = Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) } },
    )
}

/** Top bar while selecting: count, My List, watched, delete; group as series and select all behind "⋮". */
@Composable
fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onFavorite: () -> Unit,
    onWatched: () -> Unit,
    onDelete: () -> Unit,
    onDownload: () -> Unit,
    onGroup: () -> Unit,
    onSelectAll: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Cancel selection", tint = Color.White) }
        Text("$count selected", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
        IconButton(onClick = onFavorite) { Icon(Icons.Default.Add, contentDescription = "My List", tint = Color.White) }
        IconButton(onClick = onWatched) { Icon(Icons.Default.Visibility, contentDescription = "Mark watched", tint = Color.White) }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.White) }
        Box {
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More", tint = Color.White) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Select all") },
                    leadingIcon = { Icon(Icons.Default.SelectAll, contentDescription = null) },
                    onClick = { menuOpen = false; onSelectAll() },
                )
                DropdownMenuItem(
                    text = { Text("Download") },
                    leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                    onClick = { menuOpen = false; onDownload() },
                )
                DropdownMenuItem(
                    text = { Text("Group as series") },
                    leadingIcon = { Icon(Icons.Default.VideoLibrary, contentDescription = null) },
                    onClick = { menuOpen = false; onGroup() },
                )
            }
        }
    }
}
