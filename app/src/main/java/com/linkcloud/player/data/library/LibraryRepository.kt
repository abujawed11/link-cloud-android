package com.linkcloud.player.data.library

import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.FileItem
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
