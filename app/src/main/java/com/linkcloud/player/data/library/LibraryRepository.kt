package com.linkcloud.player.data.library

import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.api.LibraryEvent
import com.linkcloud.player.data.api.SeriesAssignment
import com.linkcloud.player.data.auth.Account
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.db.LibraryDao
import com.linkcloud.player.data.db.LibraryFileEntity
import com.linkcloud.player.data.progress.ProgressSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class LibraryState(
    /** All files, newest first. */
    val cards: List<LibraryCard> = emptyList(),
    /** Something to show: the saved snapshot or the server's answer. */
    val loaded: Boolean = false,
    /** The last refresh came from the server (false = still the snapshot). */
    val fresh: Boolean = false,
    val refreshing: Boolean = false,
    /** Why the last refresh failed; null after a good one. */
    val error: String? = null,
    /** When the server's list last arrived (epoch ms), 0 = never this run. */
    val refreshedAt: Long = 0,
)

/**
 * The library: one list for the hero, Continue Watching, My List and the grid
 * (port of the Windows app's LibraryStore). Opens from the Room snapshot at
 * once, then refreshes from the server and saves the new snapshot.
 *
 * Watch state (resume points, watched, My List) comes through
 * [ProgressSync]: the cards show its local copy, so progress made in the
 * player shows at once, before (or without) the server hearing of it.
 *
 * Main thread only.
 */
@Singleton
class LibraryRepository @Inject constructor(
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val dao: LibraryDao,
    private val json: Json,
    private val sync: ProgressSync,
) {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val refreshLock = Mutex()
    private var openedFor: String? = null

    /** The server's list as last received (its own watch state, before local changes). */
    private var files: List<FileItem> = emptyList()

    init {
        // A resume point / watched / My List changed locally: redraw the cards.
        scope.launch {
            sync.version.drop(1).collect {
                if (files.isNotEmpty()) _state.update { it.copy(cards = toCards(files)) }
            }
        }
    }

    /** Shows the account's snapshot (once per account), then refreshes from the server. */
    suspend fun open(account: Account) {
        sync.attach(account)
        if (openedFor != account.key) {
            openedFor = account.key
            val snapshot = runCatching { dao.all(account.key) }
                .onFailure { AppLog.write("app.log", "library snapshot unreadable: $it") }
                .getOrDefault(emptyList())
                .mapNotNull { row -> runCatching { json.decodeFromString(FileItem.serializer(), row.json) }.getOrNull() }
            files = snapshot
            sync.load(snapshot, replaceAll = true)
            if (snapshot.isNotEmpty()) {
                _state.value = LibraryState(cards = toCards(snapshot), loaded = true)
            } else {
                _state.value = LibraryState()
            }
        }
        refresh()
    }

    /** Reloads the list from the server. On failure the old list stays, with [LibraryState.error] set. */
    suspend fun refresh() = refreshLock.withLock {
        val account = auth.account ?: return@withLock
        _state.update { it.copy(refreshing = true) }
        try {
            val files = auth.authorized { api.getFiles(includeState = true) }
            if (auth.account?.key != account.key) { // signed out / switched meanwhile
                _state.update { it.copy(refreshing = false) }
                return@withLock
            }
            this.files = files
            sync.load(files, replaceAll = true)
            _state.value = LibraryState(cards = toCards(files), loaded = true, fresh = true, refreshedAt = System.currentTimeMillis())
            AppLog.write("app.log", "library refreshed: ${files.size} files")
            saveSnapshot(account, files)
        } catch (e: CancellationException) {
            _state.update { it.copy(refreshing = false) }
            throw e
        } catch (e: Exception) {
            val message = when (e) {
                is ApiException -> e.message ?: "Server error"
                is IOException -> "Can't reach the server. Check your connection."
                else -> e.message ?: e.javaClass.simpleName
            }
            AppLog.write("app.log", "library refresh failed: $e")
            _state.update { it.copy(refreshing = false, loaded = true, error = message) }
        }
    }

    fun find(fileId: Int): LibraryCard? = _state.value.cards.firstOrNull { it.id == fileId }

    // ───────────────────────── Actions (PLAN.md section 7) ─────────────────────────
    // Each calls the server first, then changes the list at once (the live
    // event that follows finds it already done). Errors are thrown to the
    // screen, which shows them.

    /** New shown name; null or blank resets to the original. */
    suspend fun rename(fileId: Int, name: String?) {
        val file = auth.authorized { api.rename(fileId, name?.trim()?.takeIf { it.isNotEmpty() }) }
        upsert(listOf(file), removed = emptySet())
    }

    /** Puts files into a show by hand, or takes them out. */
    suspend fun setSeries(items: Collection<SeriesAssignment>) {
        if (items.isEmpty()) return
        val saved = auth.authorized { api.setSeries(items) }
        val byId = files.associateBy { it.id }
        // The answer has no watch state: keep what we have, and don't load it as "never played".
        upsert(saved.mapNotNull { f -> byId[f.id]?.let { f.copy(state = it.state) } }, removed = emptySet(), loadState = false)
    }

    /** To the Trash. Returns the ids the server actually moved (for Undo). */
    suspend fun trash(ids: Collection<Int>): List<Int> {
        val moved = if (ids.size == 1) {
            auth.authorized { api.deleteFile(ids.first()) }
            listOf(ids.first())
        } else {
            auth.authorized { api.bulk("trash", ids) }
        }
        upsert(emptyList(), removed = moved.toSet())
        return moved
    }

    /** Back from the Trash (Undo, or the Trash screen). */
    suspend fun restore(ids: Collection<Int>) {
        val restored = if (ids.size == 1) {
            listOf(auth.authorized { api.restore(ids.first()) })
        } else {
            val done = auth.authorized { api.bulk("restore", ids) }
            if (done.isEmpty()) emptyList() else auth.authorized { api.getFiles(done) }
        }
        upsert(restored, removed = emptySet())
    }

    /**
     * A live event: re-reads just those files. An id the server no longer
     * lists is gone or in the Trash. Several events close together arrive as
     * one call (see LiveEvents).
     */
    suspend fun applyLiveEvent(events: List<LibraryEvent>) {
        val removed = events.filter { it.type == "removed" }.flatMap { it.fileIds }.toSet()
        val changed = events.filter { it.type != "removed" }.flatMap { it.fileIds }.toSet() - removed
        val fetched = if (changed.isEmpty()) emptyList() else auth.authorized { api.getFiles(changed) }
        val missing = changed - fetched.map { it.id }.toSet()
        upsert(fetched, removed + missing)
        AppLog.write(
            "live.log",
            "library: ${fetched.size} updated, ${(removed + missing).size} removed (${events.mapNotNull { it.reason }.distinct().joinToString()})",
        )
    }

    /**
     * Puts [changed] in the list (replacing or adding), drops [removed], saves
     * the snapshot. [loadState] false: [changed] brings no news about watch state.
     */
    private suspend fun upsert(changed: List<FileItem>, removed: Set<Int>, loadState: Boolean = true) = refreshLock.withLock {
        val account = auth.account ?: return@withLock
        if (changed.isEmpty() && removed.isEmpty()) return@withLock
        val byId = changed.associateBy { it.id }
        val kept = files.filter { it.id !in removed && it.id !in byId }
        val updated = kept + changed.filter { it.id !in removed }
        if (updated == files) return@withLock
        files = updated
        if (loadState) sync.load(changed, replaceAll = false)
        _state.update { it.copy(cards = toCards(updated), loaded = true) }
        saveSnapshot(account, updated)
    }

    /** Sign out: forget every account's snapshot. */
    suspend fun clear() {
        openedFor = null
        files = emptyList()
        _state.value = LibraryState()
        runCatching { dao.deleteAll() }
    }

    private fun toCards(files: List<FileItem>): List<LibraryCard> =
        LibraryOrdering.sort(
            files.map { LibraryCard(sync.withLocalState(it), api.thumbnailUrl(it)) },
            LibrarySort.RecentlyAdded,
        )

    private suspend fun saveSnapshot(account: Account, files: List<FileItem>) {
        try {
            dao.replace(
                account.key,
                files.mapIndexed { i, f -> LibraryFileEntity(account.key, f.id, i, json.encodeToString(FileItem.serializer(), f)) },
            )
        } catch (e: Exception) {
            AppLog.write("app.log", "saving library snapshot failed: $e")
        }
    }
}
