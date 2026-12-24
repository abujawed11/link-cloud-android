package com.linkcloud.player.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.linkcloud.player.MainActivity
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.library.LibraryCard
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Goes through the download queue in the background, with a notification.
 * Android stops it when the network it needs is gone (or it has run for too
 * long) and starts it again later; the download continues where it was.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun auth(): AuthRepository
        fun downloads(): DownloadRepository
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        return withContext(Dispatchers.Main) {
            val auth = deps.auth()
            val downloads = deps.downloads()
            auth.restore() // a cold start: read the saved session
            if (auth.account == null) return@withContext Result.success() // signing in schedules it again
            downloads.awaitLoaded()

            val foreground = try {
                setForeground(foregroundInfo(null, 0))
                true
            } catch (e: IllegalStateException) {
                // Started by Android while the app is in the background: not allowed
                // there. It still runs, just in shorter stretches.
                AppLog.write("downloads.log", "running without a notification: ${e.message}")
                false
            }
            try {
                coroutineScope {
                    val notifier = launch {
                        while (isActive && foreground) {
                            showProgress(downloads.state.value)
                            delay(1_000)
                        }
                    }
                    val done = downloads.runQueue()
                    notifier.cancel()
                    if (done) Result.success() else Result.retry()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write("downloads.log", "download queue failed: $e")
                Result.retry()
            }
        }
    }

    private fun showProgress(state: DownloadsState) {
        val active = state.items.firstOrNull { it.status == DownloadStatus.Downloading } ?: return
        val waiting = state.items.count { it.status == DownloadStatus.Queued }
        manager(applicationContext).notify(NOTIFICATION_ID, notification(active, waiting))
    }

    private fun foregroundInfo(active: Download?, waiting: Int) =
        ForegroundInfo(NOTIFICATION_ID, notification(active, waiting), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    private fun notification(active: Download?, waiting: Int): Notification {
        val context = applicationContext
        // Creating a channel that exists does nothing.
        manager(context).createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(active?.let { LibraryCard(it.file, null).displayTitle } ?: "Downloading")
            .setContentText(
                listOfNotNull(
                    active?.let { "${(it.fraction * 100).toInt()}%" },
                    if (waiting > 0) "$waiting more waiting" else null,
                ).joinToString("  ·  "),
            )
            .setProgress(100, ((active?.fraction ?: 0f) * 100).toInt(), active == null)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val NAME = "downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 1001

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

        fun schedule(context: Context, wifiOnly: Boolean, policy: ExistingWorkPolicy) {
            val network = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
