package com.linkcloud.player.data.download

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.os.SystemClock
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.auth.Account
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.auth.AuthState
import com.linkcloud.player.data.db.DownloadDao
import com.linkcloud.player.data.db.DownloadEntity
import com.linkcloud.player.data.subtitles.SubtitleSync
import com.linkcloud.player.ui.common.formatSize
import androidx.work.ExistingWorkPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadsState(
    /** Read from the database for the signed-in account. */
    val loaded: Boolean = false,
    /** Oldest first: the order they are downloaded in. */
    val items: List<Download> = emptyList(),
    /** The worker is going through the queue (false: it waits for the network, or there is nothing to do). */
    val running: Boolean = false,
)

/** A download that waiting won't fix; [message] is for the user. */
private class DownloadFailed(message: String) : Exception(message)

/**
 * Videos downloaded to this phone (PLAN.md section 9; the Windows app's
 * DownloadManager, made to survive the app being closed). The list is in
 * Room, the data in the app's own external storage: "<id>.<ext>.part", which
 * becomes "<id>.<ext>" once complete. An interrupted download continues from
 * the end of its .part file.
 *
 * [DownloadWorker] runs the queue ([runQueue]), one video at a time, whenever
 * the network allows. The list is changed on the main thread, except for the
 * running download's progress.
 */
@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: AuthRepository,
    private val api: ApiClient,
    private val dao: DownloadDao,
    private val json: Json,
    private val subtitles: SubtitleSync,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(DownloadsState())
    val state: StateFlow<DownloadsState> = _state.asStateFlow()

    /** For badges and menus: changes only when a status does, not with every progress step. */
    val statuses: Flow<Map<Int, DownloadStatus>> =
        state.map { s -> s.items.associate { it.id to it.status } }.distinctUntilChanged()

    private val _wifiOnly = MutableStateFlow(prefs.getBoolean(KEY_WIFI_ONLY, true))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    @Volatile private var account: Account? = null // also read by the running download
    private val dbLock = Mutex()
    private val queueLock = Mutex()
    /** The video being downloaded and its job. */
    private var current: Pair<Int, Job>? = null

    init {
        scope.launch {
            auth.state.collect { s ->
                when (s) {
                    AuthState.Starting -> Unit
                    is AuthState.SignedIn -> load(s.account)
                    is AuthState.SignedOut -> unload()
                }
            }
        }
    }

    private suspend fun load(account: Account) {
        if (this.account?.key == account.key) return
        this.account = account
        val items = withContext(Dispatchers.IO) {
            runCatching { dao.all(account.key) }
                .onFailure { log("reading the downloads failed: $it") }
                .getOrDefault(emptyList())
                .mapNotNull { row -> runCatching { row.toDownload() }.getOrNull() }
        }
        _state.value = DownloadsState(loaded = true, items = items)
        // KEEP: it may be the worker itself, started by Android, that got us here.
        if (items.any { it.status == DownloadStatus.Queued }) DownloadWorker.schedule(context, _wifiOnly.value, ExistingWorkPolicy.KEEP)
    }

    /** Signed out: the files stay, and are there again when the same account signs in. */
    private fun unload() {
        account = null
        current?.second?.cancel()
        _state.value = DownloadsState()
        DownloadWorker.cancel(context)
    }

    suspend fun awaitLoaded() {
        state.first { it.loaded }
    }

    // ───────────────────────── The user's actions ─────────────────────────

    /** Adds files to the queue; paused and failed ones go on, others already there are left alone. */
    fun enqueue(files: List<FileItem>) {
        val known = _state.value.items.associateBy { it.id }
        val now = System.currentTimeMillis()
        val added = files.distinctBy { it.id }.filter { it.id !in known }.mapIndexed { i, file ->
            Download(file, DownloadStatus.Queued, received = 0, total = file.sizeBytes, addedAt = now + i)
        }
        _state.update { it.copy(items = it.items + added) }
        added.forEach { save(it.id) }
        files.mapNotNull { known[it.id] }
            .filter { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed }
            .forEach { requeue(it.id) }
        schedule()
    }

    fun pause(id: Int) {
        change(id) { if (it.status == DownloadStatus.Completed) it else it.copy(status = DownloadStatus.Paused, bytesPerSecond = 0) }
        save(id)
        current?.takeIf { it.first == id }?.second?.cancel()
    }

    /** Goes on after a pause or a failure. */
    fun resume(id: Int) {
        requeue(id)
        schedule()
    }

    private fun requeue(id: Int) {
        change(id) { it.copy(status = DownloadStatus.Queued, error = null) }
        save(id)
    }

    /** Cancels, or deletes a finished download; the data goes too. */
    fun remove(id: Int) {
        val download = find(id) ?: return
        val dir = account?.let { folder(it.key) } ?: return
        _state.update { s -> s.copy(items = s.items.filter { it.id != id }) }
        save(id)
        scope.launch {
            current?.takeIf { it.first == id }?.second?.cancelAndJoin()
            withContext(Dispatchers.IO) {
                partOf(dir, download.file).delete()
                targetOf(dir, download.file).delete()
            }
        }
    }

    fun setWifiOnly(on: Boolean) {
        _wifiOnly.value = on
        prefs.edit().putBoolean(KEY_WIFI_ONLY, on).apply()
        // The running work still has the old rule: start it anew.
        if (_state.value.items.any { it.isWaitingOrRunning }) DownloadWorker.schedule(context, on, ExistingWorkPolicy.REPLACE)
    }

    /** On mobile data with "Wi-Fi only" on: a new download won't start yet. */
    fun waitsForWifi(): Boolean =
        _wifiOnly.value && context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    // ───────────────────────── Offline playback ─────────────────────────

    /** The finished download of a file, or null. */
    suspend fun localFile(fileId: Int): File? {
        awaitLoaded()
        val download = find(fileId)?.takeIf { it.status == DownloadStatus.Completed } ?: return null
        val dir = account?.let { folder(it.key) } ?: return null
        return withContext(Dispatchers.IO) { targetOf(dir, download.file).takeIf { it.isFile } }
    }

    // ───────────────────────── The queue ─────────────────────────

    /**
     * Downloads everything queued, one at a time ([DownloadWorker] calls it).
     * True when nothing is left; false when the network or the server kept
     * failing: what's left stays queued for a later run.
     */
    suspend fun runQueue(): Boolean = queueLock.withLock {
        try {
            _state.update { it.copy(running = true) }
            var goOn = true
            while (goOn) {
                val next = _state.value.items.firstOrNull { it.status == DownloadStatus.Queued } ?: break
                goOn = supervisorScope {
                    val job = async(Dispatchers.IO) { download(next.id) }
                    current = next.id to job
                    try {
                        job.await()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive() // the worker itself was stopped
                        true // paused or removed: on to the next one
                    } finally {
                        current = null
                    }
                }
            }
            goOn
        } finally {
            _state.update { s ->
                s.copy(
                    running = false,
                    items = s.items.map {
                        if (it.status == DownloadStatus.Downloading) it.copy(status = DownloadStatus.Queued, bytesPerSecond = 0) else it
                    },
                )
            }
        }
    }

    /** One video, with retries (on an IO thread). False = stop the queue for now (it stays queued). */
    private suspend fun download(id: Int): Boolean {
        val file = find(id)?.file ?: return true
        val dir = account?.let { folder(it.key) } ?: return false
        dir.mkdirs()
        val part = partOf(dir, file)
        val target = targetOf(dir, file)
        change(id) { it.copy(status = DownloadStatus.Downloading, received = part.length(), error = null) }
        var failures = 0
        while (true) {
            val before = part.length()
            try {
                fetch(id, part)
                currentCoroutineContext().ensureActive()
                if (!part.renameTo(target)) throw DownloadFailed("The finished file couldn't be saved.")
                val size = target.length()
                change(id) { it.copy(status = DownloadStatus.Completed, received = size, total = size, bytesPerSecond = 0) }
                save(id)
                log("file $id downloaded (${formatSize(size)})")
                scope.launch { subtitles.load(id) } // for watching offline
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: DownloadFailed) {
                fail(id, e.message ?: "Failed")
                return true
            } catch (e: ApiException) {
                val code = e.statusCode
                when {
                    code == null || code == 401 -> return false // signed out: goes on after signing in
                    code == 404 -> {
                        fail(id, "The file is no longer on the server.")
                        return true
                    }
                    code < 500 && code != 429 && code != 408 -> {
                        fail(id, e.message ?: "The server refused ($code).")
                        return true
                    }
                }
                log("file $id: server error $code, trying again")
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive() // cancelling closes the connection, which ends up here
                if (dir.usableSpace < FULL_DISK_BYTES) {
                    fail(id, "The phone's storage is full.")
                    return true
                }
                log("file $id: ${e.message ?: e}, trying again")
            }
            if (part.length() > before) failures = 0 // it got somewhere: start counting again
            if (++failures > MAX_FAILURES) return false
            change(id) { it.copy(bytesPerSecond = 0) }
            delay(DownloadRules.retryDelayMs(failures))
        }
    }

    /** Fetches what [part] lacks. Returns once it is complete; throws otherwise. */
    private suspend fun fetch(id: Int, part: File) = coroutineScope {
        val offset = part.length()
        val call = AtomicReference<Call?>()
        // Reading blocks for as long as the network is silent; closing the connection ends it at once.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.get()?.cancel()
            }
        }
        try {
            auth.authorized {
                api.openDownload(api.newDownloadCall(id, offset).also(call::set))
            }.use { res -> receive(id, res, offset, part) }
        } finally {
            closer.cancel()
        }
    }

    private suspend fun receive(id: Int, res: Response, offset: Long, part: File) {
        val range = DownloadRules.parseContentRange(res.header("Content-Range"))
        val rangeStart = range?.start
        val rangeTotal = range?.total
        if (res.code == 416) {
            if (rangeTotal == offset) return // it was complete already
            part.delete()
            throw IOException("the partial file doesn't match the server's")
        }
        val known = find(id)?.total ?: 0L
        val start: Long
        val total: Long
        if (res.code == 206) {
            if (rangeStart != offset || (known > 0 && rangeTotal != null && rangeTotal != known)) {
                part.delete()
                throw IOException("the file changed on the server, starting over")
            }
            start = offset
            total = rangeTotal ?: known
        } else {
            start = 0 // the whole file, whatever was asked for
            total = res.body.contentLength().takeIf { it > 0 } ?: known
        }

        val needed = total - start
        val free = part.parentFile!!.usableSpace
        if (free < needed + KEEP_FREE_BYTES) {
            throw DownloadFailed("Not enough space: ${formatSize(needed)} to download, ${formatSize(free)} free.")
        }
        change(id) { it.copy(received = start, total = total) }
        save(id) // the real size, to compare with when it goes on later

        var received = start
        FileOutputStream(part, /* append */ start > 0).use { output ->
            val input = res.body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var windowStart = SystemClock.elapsedRealtime()
            var windowBytes = 0L
            var speed = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                received += read
                windowBytes += read
                val elapsed = SystemClock.elapsedRealtime() - windowStart
                if (elapsed >= PROGRESS_MS) {
                    currentCoroutineContext().ensureActive()
                    val now = windowBytes * 1000 / elapsed
                    speed = if (speed == 0L) now else (speed * 6 + now * 4) / 10
                    windowStart = SystemClock.elapsedRealtime()
                    windowBytes = 0
                    change(id) { it.copy(received = received, bytesPerSecond = speed) }
                }
            }
        }
        if (total > 0 && received != total) throw IOException("connection closed early ($received of $total bytes)")
    }

    private fun fail(id: Int, message: String) {
        log("file $id failed: $message")
        change(id) { it.copy(status = DownloadStatus.Failed, error = message, bytesPerSecond = 0) }
        save(id)
    }

    // ───────────────────────── Helpers ─────────────────────────

    private val Download.isWaitingOrRunning: Boolean
        get() = status == DownloadStatus.Queued || status == DownloadStatus.Downloading

    fun find(id: Int): Download? = _state.value.items.firstOrNull { it.id == id }

    private fun change(id: Int, transform: (Download) -> Download) = _state.update { s ->
        s.copy(items = s.items.map { if (it.id == id) transform(it) else it })
    }

    /** Writes the download as it is by then to the database (gone from the list = deleted). */
    private fun save(id: Int) {
        val key = account?.key ?: return
        scope.launch {
            dbLock.withLock {
                if (account?.key != key) return@withLock
                try {
                    val download = find(id)
                    if (download == null) dao.delete(key, id) else dao.put(download.toRow(key))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("saving download $id failed: $e")
                }
            }
        }
    }

    private fun Download.toRow(key: String) = DownloadEntity(
        account = key,
        fileId = id,
        json = json.encodeToString(FileItem.serializer(), file),
        status = (if (status == DownloadStatus.Downloading) DownloadStatus.Queued else status).name,
        total = total,
        error = error,
        addedAt = addedAt,
    )

    private fun DownloadEntity.toDownload(): Download {
        val file = json.let { this@DownloadRepository.json.decodeFromString(FileItem.serializer(), it) }
        val dir = folder(account)
        val saved = DownloadStatus.entries.firstOrNull { it.name == status } ?: DownloadStatus.Queued
        val target = targetOf(dir, file)
        val lost = saved == DownloadStatus.Completed && !target.isFile
        return Download(
            file = file,
            status = if (lost) DownloadStatus.Failed else saved,
            received = if (saved == DownloadStatus.Completed) target.length() else partOf(dir, file).length(),
            total = total,
            error = if (lost) "The downloaded file is gone from the phone." else error,
            addedAt = addedAt,
        )
    }

    /**
     * Something was queued. While the queue is being worked on: run once more
     * after it, in case it was just finishing. Otherwise start now, whatever
     * wait an earlier failure left behind.
     */
    private fun schedule() = DownloadWorker.schedule(
        context,
        _wifiOnly.value,
        if (_state.value.running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
    )

    /** File ids are only unique per server, so every account has a folder of its own. */
    private fun folder(accountKey: String): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
        "downloads/" + Integer.toHexString(accountKey.hashCode()),
    )

    private fun targetOf(dir: File, file: FileItem) = File(dir, DownloadRules.fileName(file))
    private fun partOf(dir: File, file: FileItem) = File(dir, DownloadRules.fileName(file) + ".part")

    private fun log(message: String) = AppLog.write("downloads.log", message)

    private companion object {
        const val KEY_WIFI_ONLY = "download_wifi_only"
        /** Failures in a row, without any data in between, before the queue waits for WorkManager's next try. */
        const val MAX_FAILURES = 5
        const val PROGRESS_MS = 500L
        const val MB = 1024L * 1024
        /** Left free for the phone itself. */
        const val KEEP_FREE_BYTES = 200 * MB
        const val FULL_DISK_BYTES = 10 * MB
    }
}
