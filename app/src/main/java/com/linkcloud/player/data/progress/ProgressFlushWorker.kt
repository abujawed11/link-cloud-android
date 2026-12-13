package com.linkcloud.player.data.progress

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.auth.AuthRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Sends queued watch progress once the network is available, even if the
 * app was closed or killed right after the change (PLAN.md section 8).
 * Scheduled by [ProgressSync] whenever it queues something; when the app
 * already sent it, this run finds an empty queue and ends at once.
 */
class ProgressFlushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun auth(): AuthRepository
        fun progressSync(): ProgressSync
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        return withContext(Dispatchers.Main) {
            try {
                val auth = deps.auth()
                auth.restore() // a cold start: read the saved session
                val account = auth.account ?: return@withContext Result.success() // signed out: nothing to send as
                val sync = deps.progressSync()
                sync.attach(account)
                if (sync.flush()) {
                    Result.success()
                } else {
                    AppLog.write("sync.log", "background flush: ${sync.pendingCount} change(s) still queued, retrying later")
                    Result.retry()
                }
            } catch (e: Exception) {
                AppLog.write("sync.log", "background flush failed: $e")
                Result.retry()
            }
        }
    }

    companion object {
        private const val NAME = "progress-flush"

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<ProgressFlushWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                // The app sends straight away itself; this is the safety net.
                .setInitialDelay(1, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            // KEEP: one is enough; it sends the whole queue.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
