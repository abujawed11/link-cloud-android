package com.linkcloud.player.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.SeriesAssignment
import com.linkcloud.player.data.api.ShareLink
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryEntry
import com.linkcloud.player.data.library.LibraryOrdering
import com.linkcloud.player.data.library.LibraryRepository
import com.linkcloud.player.data.library.LibrarySeries
import com.linkcloud.player.data.library.LibrarySort
import com.linkcloud.player.data.library.SeriesCard
import com.linkcloud.player.data.library.SeriesEditing
import com.linkcloud.player.data.progress.ProgressSync
import com.linkcloud.player.ui.downloads.start
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

data class HomeUi(
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** Showing the saved snapshot because the server couldn't be reached. */
    val offline: Boolean = false,
    val query: String = "",
    val sort: LibrarySort = LibrarySort.RecentlyAdded,
    /** The grid shows only what is on this phone. */
    val onlyDownloaded: Boolean = false,
    /** Most recent Continue Watching item, else the newest video. Hidden while searching. */
    val hero: LibraryCard? = null,
    val continueWatching: List<LibraryCard> = emptyList(),
    /** Only its title shows (tapping it folds and unfolds; remembered). */
    val continueFolded: Boolean = false,
    val favorites: List<LibraryCard> = emptyList(),
    /** "My Library": every show and other file (or the search results), sorted. */
    val grid: List<LibraryEntry> = emptyList(),
    /** Every show by its key, also while searching (the show page always has all episodes). */
    val series: Map<String, SeriesCard> = emptyMap(),
    val totalCount: Int = 0,
    /** Multi-select: the chosen files (empty = not selecting). */
    val selection: Set<Int> = emptySet(),
) {
    val searching: Boolean get() = query.isNotBlank()
    val selecting: Boolean get() = selection.isNotEmpty()
}

/** One-off things for the screen to show or do. */
sealed interface HomeEvent {
    /** A snackbar; with Undo when there is something to put back: [undoTrash] = ids to restore, [undoSeries] = the shows set before. */
    data class Message(
        val text: String,
        val undoTrash: List<Int>? = null,
        val undoSeries: List<SeriesAssignment>? = null,
    ) : HomeEvent {
        val canUndo: Boolean get() = undoTrash != null || undoSeries != null
    }

    /** Open the Android share sheet. */
    data class Share(val subject: String, val text: String) : HomeEvent
}

/** The details sheet's share links: null while loading. */
data class SharesUi(val fileId: Int = 0, val links: List<ShareLink>? = null, val error: String? = null)

/** Why an action failed, for a snackbar. */
internal fun errorText(e: Exception): String = when (e) {
    is ApiException -> e.message ?: "Server error"
    is IOException -> "Can't reach the server"
    else -> e.message ?: e.javaClass.simpleName
}

/** The share sheet's content for a new link. */
internal fun shareEvent(card: LibraryCard, link: ShareLink): HomeEvent.Share {
    val url = link.url ?: throw ApiException("The server returned no link")
    val text = buildString {
        append(card.displayTitle).append('\n').append(url)
        link.downloadUrl?.let { append("\nDownload: ").append(it) }
    }
    return HomeEvent.Share(card.displayTitle, text)
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val auth: AuthRepository,
    private val library: LibraryRepository,
    private val sync: ProgressSync,
    private val api: ApiClient,
    private val downloads: DownloadRepository,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val query = MutableStateFlow("")
    private val sort = MutableStateFlow(LibrarySort.RecentlyAdded)
    private val selection = MutableStateFlow<Set<Int>>(emptySet())
    private val continueFolded = MutableStateFlow(false)
    private val onlyDownloaded = MutableStateFlow(false)

    /** @param downloaded the files on this phone while only those are shown, else null. */
    private data class View(val continueFolded: Boolean, val downloaded: Set<Int>?)

    private val view = combine(continueFolded, onlyDownloaded, downloads.statuses) { folded, only, statuses ->
        View(folded, if (only) statuses.filterValues { it == DownloadStatus.Completed }.keys else null)
    }
    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()
    private val _shares = MutableStateFlow(SharesUi())
    val shares: StateFlow<SharesUi> = _shares.asStateFlow()

    /** For the account button's initial and menu. */
    val accountEmail: String? = auth.account?.email

    val ui: StateFlow<HomeUi> = combine(library.state, query, sort, selection, view) { lib, q, s, selected, shown ->
        val searching = q.isNotBlank()
        val continueWatching = LibraryOrdering.continueWatching(lib.cards)
        val series = LibrarySeries.group(lib.cards)
        val gridCards = shown.downloaded?.let { ids -> lib.cards.filter { it.id in ids } }
        HomeUi(
            loaded = lib.loaded,
            refreshing = lib.refreshing,
            error = lib.error,
            offline = lib.error != null && lib.cards.isNotEmpty(),
            query = q,
            sort = s,
            hero = if (searching) null else continueWatching.firstOrNull() ?: lib.cards.firstOrNull { it.file.isVideo },
            continueWatching = if (searching) emptyList() else continueWatching,
            continueFolded = shown.continueFolded,
            onlyDownloaded = shown.downloaded != null,
            favorites = if (searching) emptyList() else LibraryOrdering.favorites(lib.cards),
            grid = if (gridCards == null) LibrarySeries.entries(lib.cards, series, q, s)
            else LibrarySeries.entries(gridCards, LibrarySeries.group(gridCards), q, s),
            series = series,
            totalCount = lib.cards.size,
            // A file deleted meanwhile (here or on another device) drops out of the selection.
            selection = if (selected.isEmpty()) selected else selected.intersect(lib.cards.mapTo(HashSet()) { it.id }),
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

    init {
        viewModelScope.launch {
            val (saved, folded) = withContext(Dispatchers.IO) {
                prefs.getString(KEY_SORT, null) to prefs.getBoolean(KEY_CONTINUE_FOLDED, false)
            }
            continueFolded.value = folded
            LibrarySort.entries.firstOrNull { it.name == saved }?.let { sort.value = it }
        }
        auth.account?.let { account -> viewModelScope.launch { library.open(account) } }
    }

    fun setQuery(text: String) {
        query.value = text
    }

    fun setSort(value: LibrarySort) {
        sort.value = value
        viewModelScope.launch(Dispatchers.IO) { prefs.edit().putString(KEY_SORT, value.name).apply() }
    }

    fun toggleOnlyDownloaded() {
        onlyDownloaded.value = !onlyDownloaded.value
    }

    fun toggleContinueFolded() {
        val folded = !continueFolded.value
        continueFolded.value = folded
        viewModelScope.launch(Dispatchers.IO) { prefs.edit().putBoolean(KEY_CONTINUE_FOLDED, folded).apply() }
    }

    fun refresh() {
        viewModelScope.launch { library.refresh() }
    }

    /**
     * Back on the screen (e.g. from the player, or another device may have
     * watched something): refresh if the list is more than a minute old.
     */
    fun onScreenStarted() {
        val state = library.state.value
        if (state.refreshedAt > 0 && !state.refreshing && System.currentTimeMillis() - state.refreshedAt > 60_000) refresh()
    }

    // ───────────────────────── Card actions ─────────────────────────

    fun toggleFavorite(card: LibraryCard) {
        sync.setFavorite(card.id, !card.isFavorite)
        message(if (card.isFavorite) "Removed from My List" else "Added to My List")
    }

    fun setWatched(card: LibraryCard, watched: Boolean) {
        sync.setWatched(card.id, watched)
        message(if (watched) "Marked as watched" else "Marked as unwatched")
    }

    /** Every episode of the show, to or from My List. */
    fun setSeriesFavorite(show: SeriesCard, favorite: Boolean) {
        show.episodes.forEach { sync.setFavorite(it.id, favorite) }
        message("${show.name}: " + if (favorite) "added to My List" else "removed from My List")
    }

    fun setSeriesWatched(show: SeriesCard, watched: Boolean) {
        show.episodes.forEach { sync.setWatched(it.id, watched) }
        message("${show.name}: " + if (watched) "marked as watched" else "marked as unwatched")
    }

    fun removeFromContinueWatching(card: LibraryCard) {
        sync.clearProgress(card.id)
        message("Removed from Continue Watching")
    }

    /** [name] null or blank = back to the original name. */
    fun rename(card: LibraryCard, name: String?) = launchAction("Rename failed") {
        library.rename(card.id, name)
        message(if (name.isNullOrBlank()) "Name reset" else "Renamed")
    }

    /** To the Trash, with Undo. */
    fun trash(ids: Collection<Int>) = launchAction("Delete failed") {
        val moved = library.trash(ids)
        selection.value = emptySet()
        if (moved.isNotEmpty()) {
            _events.emit(
                HomeEvent.Message(if (moved.size == 1) "Moved to Trash" else "${moved.size} items moved to Trash", undoTrash = moved),
            )
        }
    }

    fun undoTrash(ids: List<Int>) = launchAction("Restore failed") {
        library.restore(ids)
    }

    // ───────────────────────── Downloads ─────────────────────────

    fun download(cards: List<LibraryCard>) = message(downloads.start(cards))

    fun downloadSelected() {
        download(selectedCards())
        selection.value = emptySet()
    }

    fun removeDownload(card: LibraryCard) {
        val done = downloads.find(card.id)?.status == DownloadStatus.Completed
        downloads.remove(card.id)
        message(if (done) "Deleted from this phone" else "Download cancelled")
    }

    // ───────────────────────── Series set by hand ─────────────────────────
    // Saved on the server for every device; each with Undo.

    /** "Add to a series" / "Edit episode info". */
    fun setEpisode(card: LibraryCard, name: String, season: Int?, episode: Int?) =
        applySeries(listOf(card), listOf(SeriesAssignment(card.id, name.trim(), season, episode))) {
            "Saved as ${library.find(card.id)?.displayTitle ?: name}"
        }

    /** Forgets what was set by hand: the name decides again. */
    fun resetSeries(card: LibraryCard) =
        applySeries(listOf(card), listOf(SeriesAssignment(card.id, null, null, null))) {
            val now = library.find(card.id)
            if (now?.episode != null) "Back to automatic: ${now.displayTitle}" else "Back to automatic: not in a series"
        }

    /** The video shows on its own, even if its name reads as an episode. */
    fun removeFromSeries(card: LibraryCard) =
        applySeries(listOf(card), listOf(SeriesAssignment(card.id, "", null, null))) { "Removed from ${card.episode?.series ?: "the series"}" }

    fun groupAsSeries(cards: List<LibraryCard>, name: String, season: Int?) {
        val items = SeriesEditing.planGroup(cards, name, season, ui.value.series)
        applySeries(cards, items) {
            selection.value = emptySet()
            if (items.size == 1) "Added to ${name.trim()}" else "Grouped ${items.size} videos as ${name.trim()}"
        }
    }

    fun renameSeries(show: SeriesCard, name: String) {
        if (name.trim() == show.name) return
        applySeries(show.episodes, SeriesEditing.planRename(show, name)) { "Renamed series to ${name.trim()}" }
    }

    fun ungroupSeries(show: SeriesCard) =
        applySeries(show.episodes, show.episodes.map { SeriesAssignment(it.id, "", null, null) }) {
            "Ungrouped ${show.name} into ${show.episodes.size} videos"
        }

    fun undoSeries(before: List<SeriesAssignment>) = launchAction("Undo failed") {
        library.setSeries(before)
        message("Undone")
    }

    private fun applySeries(cards: List<LibraryCard>, items: List<SeriesAssignment>, done: () -> String) =
        launchAction("Couldn't save the series") {
            val ids = items.mapTo(HashSet()) { it.fileId }
            val before = cards.filter { it.id in ids }.map { SeriesAssignment.current(it.file) }
            library.setSeries(items)
            _events.emit(HomeEvent.Message(done(), undoSeries = before))
        }

    /** The selected videos for "Group as series"; null (and a message) when there are none. */
    fun selectedVideos(): List<LibraryCard>? {
        val videos = SeriesEditing.videosInOrder(selectedCards())
        if (videos.isEmpty()) message("Only videos can be grouped into a series.")
        return videos.takeIf { it.isNotEmpty() }
    }

    // ───────────────────────── Multi-select ─────────────────────────

    fun toggleSelected(card: LibraryCard) {
        selection.value = selection.value.let { if (card.id in it) it - card.id else it + card.id }
    }

    /** A show: adds all its episodes; if they are all selected already, removes them. */
    fun toggleSelected(show: SeriesCard) {
        val ids = show.episodes.mapTo(HashSet()) { it.id }
        selection.value = selection.value.let { if (it.containsAll(ids)) it - ids else it + ids }
    }

    /** Everything on screen: the grid (the search results while searching), or a show's open season. */
    fun selectAll(cards: List<LibraryCard>) {
        selection.value = cards.mapTo(HashSet()) { it.id }
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    /** Adds the selection to My List; if all of it is already there, removes it. */
    fun favoriteSelected() {
        val cards = selectedCards()
        val add = cards.any { !it.isFavorite }
        cards.forEach { sync.setFavorite(it.id, add) }
        selection.value = emptySet()
        message(if (add) "Added ${cards.size} to My List" else "Removed ${cards.size} from My List")
    }

    /** Marks the selection watched; if all of it is already watched, unwatched. */
    fun watchedSelected() {
        val cards = selectedCards()
        val watched = cards.any { !it.isWatched }
        cards.forEach { sync.setWatched(it.id, watched) }
        selection.value = emptySet()
        message(if (watched) "Marked ${cards.size} as watched" else "Marked ${cards.size} as unwatched")
    }

    fun trashSelected() = trash(selection.value)

    private fun selectedCards(): List<LibraryCard> {
        val ids = selection.value
        return library.state.value.cards.filter { it.id in ids }
    }

    // ───────────────────────── Share links ─────────────────────────

    /** For the details sheet. */
    fun loadShares(fileId: Int) {
        _shares.value = SharesUi(fileId)
        viewModelScope.launch {
            _shares.value = try {
                SharesUi(fileId, auth.authorized { api.getShares(fileId) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SharesUi(fileId, emptyList(), errorText(e))
            }
        }
    }

    fun revokeShare(link: ShareLink) = launchAction("Revoke failed") {
        auth.authorized { api.revokeShare(link.id) }
        _shares.value.let { if (it.fileId == link.fileId) _shares.value = it.copy(links = it.links?.filter { l -> l.id != link.id }) }
        message("Link revoked")
    }

    /** Makes a link and opens the share sheet with it. */
    fun createShare(card: LibraryCard, expiresInSeconds: Long, allowDownload: Boolean) = launchAction("Couldn't create the link") {
        val link = auth.authorized { api.createShare(card.id, expiresInSeconds, allowDownload) }
        _events.emit(shareEvent(card, link))
        if (_shares.value.fileId == card.id) loadShares(card.id)
    }

    private fun message(text: String) {
        _events.tryEmit(HomeEvent.Message(text))
    }

    /** Runs a server action; a failure becomes a snackbar ("[what]: why"). */
    private fun launchAction(what: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.emit(HomeEvent.Message("$what: ${errorText(e)}"))
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            // Library first: signing out leaves this screen, which cancels this scope.
            library.clear()
            auth.signOut()
        }
    }

    private companion object {
        const val KEY_SORT = "library_sort"
        const val KEY_CONTINUE_FOLDED = "continue_watching_folded"
    }
}
