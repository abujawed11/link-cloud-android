package com.linkcloud.player.ui.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard

/** Every file with a download, by file id: for badges and menus anywhere in the app. */
val LocalDownloads = compositionLocalOf<Map<Int, DownloadStatus>> { emptyMap() }

/** Queues [cards] and says so: the text for the snackbar. Finished downloads are left alone. */
fun DownloadRepository.start(cards: List<LibraryCard>): String {
    val wanted = cards.filter { find(it.id)?.status != DownloadStatus.Completed }
    if (wanted.isEmpty()) return if (cards.size == 1) "Already downloaded" else "All of them are downloaded already"
    enqueue(wanted.map { it.file })
    val what = if (wanted.size == 1) "\"${wanted[0].displayTitle}\"" else "${wanted.size} videos"
    return if (waitsForWifi()) "$what will download on Wi-Fi" else "Downloading $what"
}

/**
 * Starts a download, asking once for the notification it runs with (Android
 * 13+). It downloads whatever the answer is: only the notification is hidden.
 */
@Composable
fun rememberDownloadStarter(): (start: () -> Unit) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(context, ask) {
        { start ->
            start()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                ask.launch(Manifest.permission.POST_NOTIFICATIONS) // Android itself stops asking after two refusals
            }
        }
    }
}

/** On a thumbnail: downloaded, or on its way. Nothing for other files. */
@Composable
fun DownloadBadge(fileId: Int, modifier: Modifier = Modifier) {
    val status = LocalDownloads.current[fileId]
    val done = status == DownloadStatus.Completed
    if (!done && status != DownloadStatus.Downloading && status != DownloadStatus.Queued) return
    Box(modifier.size(22.dp).background(Color.Black.copy(alpha = 0.8f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            if (done) Icons.Default.DownloadDone else Icons.Default.Downloading,
            contentDescription = if (done) "Downloaded" else "Downloading",
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
    }
}
