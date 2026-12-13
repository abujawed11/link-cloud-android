package com.linkcloud.player.data.progress

import android.content.Context
import androidx.annotation.MainThread
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.api.FileState
import com.linkcloud.player.data.auth.Account
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.db.PendingStateDao
import com.linkcloud.player.data.db.PendingStateEntity
import com.linkcloud.player.data.library.Dates
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watch state on the server: resume points, watched and My List (port of the
 * Windows app's ProgressSync; same rules, so devices agree).
 *
 * Every change is applied to the local copy at once (the UI never waits on
 * the network) and queued for the server. While playing, a resume point is
 * queued at most every [SEND_INTERVAL_MS], plus on pause, seek, end and
 * close. The queue lives in Room (per account), so changes made offline or
 * just before the app is killed are sent later: by the 30 s retry, the next
 * library refresh, the next start, or [ProgressFlushWorker] (WorkManager,
 * runs once the network is back even if the app isn't open).
 *
 * The server keeps the newest resume point (last-write-wins on the client's
 * timestamp), so a late offline write can't overwrite a newer one.
 *
 * Main thread only (all state lives on it; Room and network calls switch away).
 */
@Singleton
class ProgressSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val dao: PendingStateDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveLock = Mutex()

    private var account: String? = null
    private val states = HashMap<Int, LocalState>()
    private val pending = LinkedHashMap<Int, PendingChange>()
    private val lastQueued = HashMap<Int, Long>()
    private var nextSeq = 0L
    private var retryJob: Job? = null

    private val sending = MutableStateFlow(false)

    /** Bumped whenever any file's local state changes (the library re-reads its cards). */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Changes not yet confirmed by the server. */
    val pendingCount: Int get() = pending.size

    /**
     * Uses this account's queue (loaded from Room). Call before [load]; a
     * different account drops the previous one's in-memory state.
     */
    @MainThread
    suspend fun attach(account: Account) {
        if (this.account == account.key) return
        val rows = withContext(Dispatchers.IO) {
            runCatching { dao.all(account.key) }
                .onFailure { AppLog.write("sync.log", "reading the progress queue failed: $it") }
                .getOrDefault(emptyList())
        }
        this.account = account.key
        states.clear()
        pending.clear()
        lastQueued.clear()
        rows.forEach { pending[it.fileId] = it.toChange() }
        nextSeq = (rows.maxOfOrNull { it.seq } ?: 0L) + 1
        if (pending.isNotEmpty()) AppLog.write("sync.log", "${pending.size} queued change(s) from before")
        bump()
        kick()
    }

    /** The local state for a file (server's + queued changes), or null if never seen. */
    @MainThread
    fun state(fileId: Int): LocalState? = states[fileId]

    /** [file] with its watch state replaced by the local one. */
    @MainThread
    fun withLocalState(file: FileItem): FileItem = states[file.id]?.let { file.copy(state = it.toFileState()) } ?: file

    /**
     * Takes the server's state from a file list. Queued changes not yet on
     * the server are laid on top, so they don't flicker back to the old value.
     */
    @MainThread
    fun load(files: List<FileItem>, replaceAll: Boolean) {
        if (replaceAll) states.clear()
        for (file in files) {
            val state = LocalState.from(file.state)
            pending[file.id]?.let { StateRules.applyPending(state, it) }
            states[file.id] = state
        }
        bump()
        kick() // the server answered, so it's worth sending anything queued
    }

    // ───────────────────────── Changes ─────────────────────────

    /**
     * The player's current position. Applied locally every time; sent at most
     * every [SEND_INTERVAL_MS] unless [force] (pause, seek, close). Past 95 %
     * the file counts as watched and its resume point is cleared.
     */
    @MainThread
    fun reportPosition(fileId: Int, positionMs: Long, durationMs: Long, force: Boolean = false) {
        val now = now()
        val state = getOrCreate(fileId)
        val hadResumePoint = state.positionMs > 0
        StateRules.applyProgress(state, positionMs, durationMs, now, null)
        bump()

        val finishedNow = hadResumePoint && state.positionMs == 0L
        val last = lastQueued[fileId]
        if (force || finishedNow || last == null || now - last >= SEND_INTERVAL_MS) {
            queueProgress(fileId, positionMs, durationMs, now, null)
        }
    }

    /** Played to the end. */
    @MainThread
    fun markFinished(fileId: Int, durationMs: Long) {
        if (durationMs > 0) reportPosition(fileId, durationMs, durationMs, force = true) else setWatched(fileId, true)
    }

    /** "Remove from Continue Watching": clears the resume point, keeps watched / My List. */
    @MainThread
    fun clearProgress(fileId: Int) {
        val now = now()
        StateRules.applyProgress(getOrCreate(fileId), 0, 0, now, null)
        bump()
        queueProgress(fileId, 0, 0, now, null)
    }

    /** Mark as watched / unwatched. Either way the resume point is cleared. */
    @MainThread
    fun setWatched(fileId: Int, watched: Boolean) {
        val now = now()
        StateRules.applyWatched(getOrCreate(fileId), watched, now)
        bump()
        val change = pendingFor(fileId)
        change.watched = watched
        change.flagsAt = now
        change.hasProgress = false // older than this, so the server would ignore it anyway
        change.version++
        changed()
    }

    @MainThread
    fun setFavorite(fileId: Int, favorite: Boolean) {
        getOrCreate(fileId).favorite = favorite
        bump()
        val change = pendingFor(fileId)
        change.favorite = favorite
        change.flagsAt = now()
        change.version++
        changed()
    }

    private fun queueProgress(fileId: Int, positionMs: Long, durationMs: Long, at: Long, lastWatchedAt: Long?) {
        val change = pendingFor(fileId)
        change.hasProgress = true
        change.positionMs = positionMs
        change.durationMs = durationMs
        change.progressAt = at
        change.lastWatchedAt = lastWatchedAt
        change.version++
        lastQueued[fileId] = at
        changed()
    }

    private fun changed() {
        savePending()
        ProgressFlushWorker.schedule(context)
        kick()
    }

    private fun getOrCreate(fileId: Int): LocalState = states.getOrPut(fileId) { LocalState() }

    private fun pendingFor(fileId: Int): PendingChange = pending.getOrPut(fileId) { PendingChange(seq = nextSeq++) }

    private fun bump() {
        _version.value++
    }

    // The server stores milliseconds; matching that keeps timestamps comparable.
    private fun now(): Long = System.currentTimeMillis()

    // ───────────────────────── Sending ─────────────────────────

    /** Sends whatever is queued, unless a send is already running. */
    @MainThread
    fun kick() {
        if (sending.value || pending.isEmpty() || account == null || auth.account?.key != account) return
        sending.value = true
        scope.launch {
            try {
                sendQueued()
            } finally {
                sending.value = false
            }
        }
    }

    /**
     * Sends everything queued and waits for it. True if the queue is empty
     * afterwards (for [ProgressFlushWorker]).
     */
    @MainThread
    suspend fun flush(): Boolean {
        kick()
        sending.first { !it }
        return pending.isEmpty()
    }

    private suspend fun sendQueued() {
        val forAccount = account
        while (pending.isNotEmpty() && account == forAccount) {
            val (fileId, current) = pending.entries.first()
            val sent = current.copy()
            val server: LocalState? = try {
                send(fileId, sent)?.let { LocalState.from(it) }
            } catch (e: ApiException) {
                if (isPermanent(e)) {
                    // The file is gone (deleted or trashed) or the server refused
                    // the values: retrying won't help.
                    AppLog.write("sync.log", "dropped change for file $fileId: ${e.message} (${e.statusCode})")
                    null
                } else {
                    retryLater(fileId, e)
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline, timed out, signed out: keep it queued, try again later.
                retryLater(fileId, e)
                return
            }

            if (account != forAccount) return
            pending[fileId]?.let { now ->
                if (now.version == sent.version) {
                    pending.remove(fileId)
                } else if (now.flagsAt == sent.flagsAt) {
                    // The flags went through; a newer resume point is still to send.
                    now.watched = null
                    now.favorite = null
                }
            }
            savePending()
            if (server != null && StateRules.adopt(getOrCreate(fileId), server, pending[fileId])) bump()
        }
        retryJob?.cancel()
        retryJob = null
    }

    private fun retryLater(fileId: Int, e: Exception) {
        AppLog.write("sync.log", "state sync for file $fileId failed, will retry: ${e.message ?: e.javaClass.simpleName}")
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            delay(RETRY_INTERVAL_MS)
            retryJob = null
            kick()
        }
    }

    private suspend fun send(fileId: Int, change: PendingChange) = auth.authorized {
        var result: FileState? = null
        if (change.watched != null || change.favorite != null) {
            result = api.patchState(fileId, change.watched, change.favorite, Dates.iso(change.flagsAt))
        }
        if (change.hasProgress) {
            result = api.putProgress(
                fileId,
                change.positionMs,
                change.durationMs,
                Dates.iso(change.progressAt),
                change.lastWatchedAt?.let(Dates::iso),
            )
        }
        result
    }

    private fun isPermanent(e: ApiException) =
        e.statusCode == 400 || (e.statusCode == 404 && e.message == "File not found")

    // ───────────────────────── Queue on disk ─────────────────────────

    private fun savePending() {
        val key = account ?: return
        val rows = pending.map { (id, c) -> c.toEntity(key, id) }
        scope.launch {
            // In order: each save holds the whole queue as it was when called.
            saveLock.withLock {
                withContext(Dispatchers.IO) {
                    runCatching { dao.replace(key, rows) }
                        .onFailure { AppLog.write("sync.log", "saving the progress queue failed: $it") }
                }
            }
        }
    }

    companion object {
        const val SEND_INTERVAL_MS = 15_000L
        const val RETRY_INTERVAL_MS = 30_000L

        private fun PendingStateEntity.toChange() = PendingChange(
            hasProgress = hasProgress,
            positionMs = positionMs,
            durationMs = durationMs,
            progressAt = progressAt,
            lastWatchedAt = lastWatchedAt,
            watched = watched,
            favorite = favorite,
            flagsAt = flagsAt,
            version = version,
            seq = seq,
        )

        private fun PendingChange.toEntity(account: String, fileId: Int) = PendingStateEntity(
            account = account,
            fileId = fileId,
            seq = seq,
            hasProgress = hasProgress,
            positionMs = positionMs,
            durationMs = durationMs,
            progressAt = progressAt,
            lastWatchedAt = lastWatchedAt,
            watched = watched,
            favorite = favorite,
            flagsAt = flagsAt,
            version = version,
        )
    }
}
