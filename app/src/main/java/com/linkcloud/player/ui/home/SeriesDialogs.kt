package com.linkcloud.player.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.SeriesCard
import com.linkcloud.player.data.library.SeriesEditing
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.TextSecondary

/** One video: "Add to a series" / "Edit episode info". [onReset] forgets what was set by hand. */
@Composable
fun EpisodeDialog(
    card: LibraryCard,
    series: Map<String, SeriesCard>,
    onSave: (name: String, season: Int?, episode: Int?) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val episode = card.episode
    val name = episode?.series ?: card.title
    val number = episode?.number?.takeIf { it > 0 }
        ?: SeriesEditing.nextFreeEpisode(series, name, episode?.seasonNumber ?: 1, exceptId = card.id)
    SeriesForm(
        title = if (episode != null) "Edit episode info" else "Add to a series",
        text = "Groups the video into a show, on every device. The file keeps its name:\n${card.file.originalName}",
        name = name,
        season = if (episode != null) episode.season?.toString().orEmpty() else "1",
        episode = number.toString(),
        saveLabel = "Save",
        onSave = onSave,
        onReset = onReset.takeIf { card.file.seriesName != null },
        onDismiss = onDismiss,
    )
}

/** Several videos into one show. */
@Composable
fun GroupSeriesDialog(videos: List<LibraryCard>, onSave: (name: String, season: Int?) -> Unit, onDismiss: () -> Unit) {
    SeriesForm(
        title = if (videos.size == 1) "Group as a series" else "Group ${videos.size} videos as a series",
        text = "Episode numbers come from the file names; videos without one are numbered in name order. " +
            "Leave Season empty to keep each video's own season.",
        name = SeriesEditing.suggestedName(videos),
        season = SeriesEditing.suggestedSeason(videos),
        episode = null,
        saveLabel = "Group",
        onSave = { name, season, _ -> onSave(name, season) },
        onDismiss = onDismiss,
    )
}

@Composable
fun RenameSeriesDialog(show: SeriesCard, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    SeriesForm(
        title = "Rename series",
        text = "The new name is saved for every episode, on every device. Season and episode numbers stay.",
        name = show.name,
        season = null,
        episode = null,
        saveLabel = "Save",
        onSave = { name, _, _ -> onSave(name) },
        onDismiss = onDismiss,
    )
}

/** Series name, and the season and episode boxes unless they are null. Says what's wrong when Save is tapped. */
@Composable
private fun SeriesForm(
    title: String,
    text: String,
    name: String,
    season: String?,
    episode: String?,
    saveLabel: String,
    onSave: (name: String, season: Int?, episode: Int?) -> Unit,
    onDismiss: () -> Unit,
    onReset: (() -> Unit)? = null,
) {
    var nameText by rememberSaveable { mutableStateOf(name) }
    var seasonText by rememberSaveable { mutableStateOf(season.orEmpty()) }
    var episodeText by rememberSaveable { mutableStateOf(episode.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, fontSize = 13.sp, color = TextSecondary)
                OutlinedTextField(
                    value = nameText,
                    onValueChange = { nameText = it.take(SeriesEditing.MAX_NAME); error = null },
                    label = { Text("Series name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (season != null || episode != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (season != null) {
                            NumberField("Season", seasonText, { seasonText = it; error = null }, Modifier.weight(1f))
                        }
                        if (episode != null) {
                            NumberField("Episode", episodeText, { episodeText = it; error = null }, Modifier.weight(1f))
                        }
                    }
                }
                error?.let { Text(it, fontSize = 13.sp, color = Danger, modifier = Modifier.padding(top = 2.dp)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val problem = SeriesEditing.validate(nameText, seasonText, episodeText, episodeRequired = episode != null)
                if (problem != null) {
                    error = problem
                } else {
                    onDismiss()
                    onSave(nameText.trim(), seasonText.toIntOrNull(), episodeText.toIntOrNull())
                }
            }) { Text(saveLabel, color = Accent) }
        },
        dismissButton = {
            Row {
                if (onReset != null) {
                    TextButton(onClick = {
                        onDismiss()
                        onReset()
                    }) { Text("Automatic", color = TextSecondary) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) }
            }
        },
    )
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onChange(typed.filter { it in '0'..'9' }.take(4)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
