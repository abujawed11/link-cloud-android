package com.linkcloud.player.ui.trash

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.ui.common.formatSize
import com.linkcloud.player.ui.home.Thumbnail
import com.linkcloud.player.ui.player.LocalMiniPlayerInset
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.Danger
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary

/** A permanent deletion waiting for "Delete forever?": one file, or everything. */
private sealed interface Confirm {
    data class One(val card: LibraryCard) : Confirm
    data object All : Confirm
}

/**
 * The Trash (the Windows app's TrashView): deleted files stay here for the
 * server's retention time (30 days by default), then go for good. Restore
 * puts a file back in the library; Delete forever and Empty Trash ask first.
 */
@Composable
fun TrashScreen(onBack: () -> Unit, vm: TrashViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    // The mini player, while it is open, counts as part of the bottom edge.
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerInset.current

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    Box(Modifier.fillMaxSize().background(Background)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text("Trash", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary, modifier = Modifier.weight(1f))
                if (ui.items.isNotEmpty()) {
                    TextButton(onClick = { confirm = Confirm.All }, enabled = !ui.busy) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = Danger, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Empty", color = Danger)
                    }
                }
            }
            when {
                ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Accent)
                }
                ui.error != null && ui.items.isEmpty() -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(ui.error!!, color = TextSecondary, textAlign = TextAlign.Center)
                    Button(onClick = vm::load) { Text("Retry") }
                }
                ui.items.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "The Trash is empty.\nDeleted files stay here for ${ui.retentionDays} days.",
                        color = TextMuted,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 4.dp, bottom = navBar + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item {
                        Text(
                            "Files here are deleted for good after ${ui.retentionDays} days.",
                            fontSize = 12.sp,
                            color = TextMuted,
                        )
                    }
                    items(ui.items, key = { it.card.id }) { item ->
                        TrashRow(
                            item,
                            enabled = !ui.busy,
                            onRestore = { vm.restore(item.card) },
                            onDelete = { confirm = Confirm.One(item.card) },
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = navBar))
    }

    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (c is Confirm.One) "Delete forever?" else "Empty the Trash?") },
            text = {
                Text(
                    when (c) {
                        is Confirm.One -> "\"${c.card.displayTitle}\" will be deleted from the server. This can't be undone."
                        Confirm.All -> "All ${ui.items.size} files in the Trash will be deleted from the server. This can't be undone."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (c) {
                        is Confirm.One -> vm.deleteForever(c.card)
                        Confirm.All -> vm.emptyTrash()
                    }
                }) { Text("Delete", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", color = TextSecondary) } },
        )
    }
}

@Composable
private fun TrashRow(item: TrashItem, enabled: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp))) {
            Thumbnail(item.card, Modifier.fillMaxSize(), showTitle = false, iconSize = 24.dp)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                item.card.displayTitle,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(formatSize(item.card.file.sizeBytes), fontSize = 12.sp, color = TextMuted)
            Text(item.daysLeftLabel, fontSize = 12.sp, color = if (item.daysLeft <= 3) Danger else TextSecondary)
        }
        IconButton(onClick = onRestore, enabled = enabled) {
            Icon(Icons.Default.RestoreFromTrash, contentDescription = "Restore", tint = Color.White)
        }
        IconButton(onClick = onDelete, enabled = enabled) {
            Icon(Icons.Default.DeleteForever, contentDescription = "Delete forever", tint = Danger)
        }
    }
}
