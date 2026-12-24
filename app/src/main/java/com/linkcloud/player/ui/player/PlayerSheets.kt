package com.linkcloud.player.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.player.Track
import com.linkcloud.player.player.VideoScale
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.Surface
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextSecondary

private const val DELAY_STEP_MS = 50L

/** The player's bottom sheets; [sheet] says which one is open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheets(
    sheet: PlayerSheet,
    ui: PlayerUi,
    showInfo: Boolean,
    onDismiss: () -> Unit,
    onAudio: (Int) -> Unit,
    onSubtitle: (Int) -> Unit,
    onRemoveSubtitle: (Int) -> Unit,
    onLoadSubtitles: () -> Unit,
    onRate: (Float) -> Unit,
    onScale: (VideoScale) -> Unit,
    onAudioDelay: (Long) -> Unit,
    onSubtitleDelay: (Long) -> Unit,
    onHardware: (Boolean) -> Unit,
    onInfo: (Boolean) -> Unit,
    onAlwaysFullscreen: (Boolean) -> Unit,
) {
    if (sheet == PlayerSheet.None) return
    val state = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded), // opens fully, no half-open stop
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Surface,
        contentColor = Color.White,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding(),
        ) {
            when (sheet) {
                PlayerSheet.Tracks -> TracksSheet(ui, onAudio, onSubtitle, onRemoveSubtitle, onLoadSubtitles = { onDismiss(); onLoadSubtitles() })
                PlayerSheet.Speed -> SpeedSheet(ui.settings.rate) { onRate(it); onDismiss() }
                PlayerSheet.Aspect -> AspectSheet(ui.settings.scale) { onScale(it); onDismiss() }
                PlayerSheet.More -> MoreSheet(ui, showInfo, onAudioDelay, onSubtitleDelay, onHardware, onInfo, onAlwaysFullscreen)
                PlayerSheet.None -> Unit
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
}

/** Audio on the left, subtitles on the right (Netflix style). */
@Composable
private fun TracksSheet(
    ui: PlayerUi,
    onAudio: (Int) -> Unit,
    onSubtitle: (Int) -> Unit,
    onRemoveSubtitle: (Int) -> Unit,
    onLoadSubtitles: () -> Unit,
) {
    var removing by remember { mutableStateOf<SubtitleOption?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f)) {
            SheetTitle("Audio")
            TrackList(ui.vlc.audioTracks, ui.vlc.audioTrack, emptyText = "No audio tracks", onSelect = onAudio)
        }
        Column(Modifier.weight(1f)) {
            SheetTitle("Subtitles")
            if (ui.subtitles.isEmpty()) Text("None in this file", color = TextMuted, fontSize = 14.sp)
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                ui.subtitles.forEach { option ->
                    CheckRow(
                        option.name,
                        option.trackId == ui.vlc.subtitleTrack,
                        onRemove = if (option.removable) ({ removing = option }) else null,
                    ) { onSubtitle(option.trackId) }
                }
            }
            TextButton(onClick = onLoadSubtitles, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Default.UploadFile, contentDescription = null, tint = Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Load subtitle file…", color = Accent)
            }
        }
    }
    removing?.let { option ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove subtitle?") },
            text = { Text("\"${option.name}\" will be removed from this video on all your devices.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    onRemoveSubtitle(option.trackId)
                }) { Text("Remove", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel", color = TextSecondary) } },
        )
    }
}

@Composable
private fun TrackList(tracks: List<Track>, selected: Int, emptyText: String, onSelect: (Int) -> Unit) {
    if (tracks.isEmpty()) {
        Text(emptyText, color = TextMuted, fontSize = 14.sp)
        return
    }
    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        tracks.forEach { track -> CheckRow(track.name, track.id == selected) { onSelect(track.id) } }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onRemove: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Check,
            contentDescription = null,
            tint = if (checked) Color.White else Color.Transparent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            fontSize = 15.sp,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal,
            color = if (checked) Color.White else TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Remove $label", tint = TextMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedSheet(current: Float, onRate: (Float) -> Unit) {
    SheetTitle("Playback speed")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PlaybackRates.forEach { rate ->
            FilterChip(
                selected = rate == current,
                onClick = { onRate(rate) },
                label = { Text(if (rate == 1f) "1x (Normal)" else formatRate(rate)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Accent,
                    selectedLabelColor = Color.White,
                    labelColor = TextSecondary,
                ),
            )
        }
    }
    Text(
        "Tip: press and hold the video for 2x while held.",
        color = TextMuted,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 14.dp),
    )
}

@Composable
private fun AspectSheet(current: VideoScale, onScale: (VideoScale) -> Unit) {
    SheetTitle("Picture size")
    VideoScale.entries.forEach { scale -> CheckRow(scale.label, scale == current) { onScale(scale) } }
    Text("Tip: pinch the video to switch between Fit and Crop.", color = TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun MoreSheet(
    ui: PlayerUi,
    showInfo: Boolean,
    onAudioDelay: (Long) -> Unit,
    onSubtitleDelay: (Long) -> Unit,
    onHardware: (Boolean) -> Unit,
    onInfo: (Boolean) -> Unit,
    onAlwaysFullscreen: (Boolean) -> Unit,
) {
    SheetTitle("More")
    DelayRow(
        "Subtitle delay",
        "If subtitles show too early, add delay.",
        ui.settings.subtitleDelayMs,
        onSubtitleDelay,
    )
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Color.White.copy(alpha = 0.08f))
    DelayRow(
        "Audio delay",
        "Bluetooth headphones are often late: try a negative value.",
        ui.settings.audioDelayMs,
        onAudioDelay,
    )
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = Color.White.copy(alpha = 0.08f))
    SwitchRow(
        "Always open in full screen",
        "Skip the page with the video's details when a video starts.",
        ui.settings.alwaysFullscreen,
        onAlwaysFullscreen,
    )
    SwitchRow(
        "Hardware decoding",
        "Turn off if the picture is green, frozen or glitchy (uses more battery).",
        ui.settings.hardware,
        onHardware,
    )
    SwitchRow("Show codec info", "What the phone is decoding, over the video.", showInfo, onInfo)
}

@Composable
private fun DelayRow(title: String, hint: String, valueMs: Long, onChange: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(hint, fontSize = 12.sp, color = TextMuted)
            }
            IconButton(onClick = { onChange(valueMs - DELAY_STEP_MS) }) {
                Icon(Icons.Default.Remove, contentDescription = "Less", tint = Color.White)
            }
            Text(
                (if (valueMs > 0) "+" else "") + "$valueMs ms",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(78.dp),
                textAlign = TextAlign.Center,
            )
            IconButton(onClick = { onChange(valueMs + DELAY_STEP_MS) }) {
                Icon(Icons.Default.Add, contentDescription = "More", tint = Color.White)
            }
        }
        if (valueMs != 0L) {
            TextButton(onClick = { onChange(0) }, modifier = Modifier.align(Alignment.End)) { Text("Reset", color = Accent) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(hint, fontSize = 12.sp, color = TextMuted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Color.White),
        )
    }
}
