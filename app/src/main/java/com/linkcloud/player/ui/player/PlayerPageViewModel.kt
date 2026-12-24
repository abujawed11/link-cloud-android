package com.linkcloud.player.ui.player

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ShareLink
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryOrdering
import com.linkcloud.player.data.library.LibraryRepository
import com.linkcloud.player.data.library.LibrarySeries
import com.linkcloud.player.data.library.SeriesCard
import com.linkcloud.player.data.progress.ProgressSync
import com.linkcloud.player.ui.PlayerRoute
import com.linkcloud.player.ui.downloads.start
import com.linkcloud.player.ui.home.HomeEvent
import com.linkcloud.player.ui.home.SharesUi
import com.linkcloud.player.ui.home.errorText
import com.linkcloud.player.ui.home.shareEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What's under the video on its page. */
data class PlayerPageUi(
    /** The video playing; null while the library loads, or if it was deleted meanwhile. */
    val card: LibraryCard? = null,
    /** Its show, when it is an episode. */
    val show: SeriesCard? = null,
    /** The episode after this one. */
    val next: LibraryCard? = null,
    /** For anything but an episode: what else to watch. */
    val moreTitle: String = "",
    val more: List<LibraryCard> = emptyList(),
)

private const val MORE_COUNT = 10

/** [cards] newest first, as the library keeps them. */
fun playerPage(cards: List<LibraryCard>, fileId: Int): PlayerPageUi {
    val card = cards.firstOrNull { it.id == fileId } ?: return PlayerPageUi()
    val episode = card.episode
    val show = episode?.let { LibrarySeries.group(cards)[it.seriesKey] }
    if (episode != null && show != null) {
        // Another copy of the same episode isn't the next one.
        val next = show.episodes.dropWhile { it.id != fileId }.drop(1).firstOrNull {
            it.episode?.seasonNumber != episode.seasonNumber || it.episode.number != episode.number
        }
        return PlayerPageUi(card, show, next)
    }
    val others = cards.filter { it.id != fileId && it.file.isPlayable }
    val watching = LibraryOrdering.continueWatching(others)
    return if (watching.isNotEmpty()) PlayerPageUi(card, moreTitle = "Continue Watching", more = watching.take(MORE_COUNT))
    else PlayerPageUi(card, moreTitle = "Recently added", more = others.take(MORE_COUNT))
}

/** The page under the video: details, actions, and what to watch next. Playing is [PlayerViewModel]'s job. */
@HiltViewModel
class PlayerPageViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    library: LibraryRepository,
    private val sync: ProgressSync,
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val downloads: DownloadRepository,
) : ViewModel() {
    private val fileId = savedStateHandle.toRoute<PlayerRoute>().fileId

    val ui: StateFlow<PlayerPageUi> = library.state
        .map { playerPage(it.cards, fileId) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlayerPageUi())

    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<HomeEvent> = _events.asSharedFlow()

    private val _shares = MutableStateFlow(SharesUi())
    val shares: StateFlow<SharesUi> = _shares.asStateFlow()

    fun toggleFavorite(card: LibraryCard) {
        sync.setFavorite(card.id, !card.isFavorite)
        _events.tryEmit(HomeEvent.Message(if (card.isFavorite) "Removed from My List" else "Added to My List"))
    }

    fun download(card: LibraryCard) {
        _events.tryEmit(HomeEvent.Message(downloads.start(listOf(card))))
    }

    fun loadShares() {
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

    fun createShare(card: LibraryCard, expiresInSeconds: Long, allowDownload: Boolean) = action("Couldn't create the link") {
        val link = auth.authorized { api.createShare(card.id, expiresInSeconds, allowDownload) }
        _events.emit(shareEvent(card, link))
        if (_shares.value.fileId == fileId) loadShares()
    }

    fun revokeShare(link: ShareLink) = action("Revoke failed") {
        auth.authorized { api.revokeShare(link.id) }
        _shares.value = _shares.value.let { it.copy(links = it.links?.filter { l -> l.id != link.id }) }
        _events.emit(HomeEvent.Message("Link revoked"))
    }

    private fun action(what: String, block: suspend () -> Unit) {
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
}
