package com.linkcloud.player.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryOrdering
import com.linkcloud.player.data.library.LibraryRepository
import com.linkcloud.player.data.library.LibrarySort
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class HomeUi(
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** Showing the saved snapshot because the server couldn't be reached. */
    val offline: Boolean = false,
    val query: String = "",
    val sort: LibrarySort = LibrarySort.RecentlyAdded,
    /** Most recent Continue Watching item, else the newest video. Hidden while searching. */
    val hero: LibraryCard? = null,
    val continueWatching: List<LibraryCard> = emptyList(),
    val favorites: List<LibraryCard> = emptyList(),
    /** "My Library": every file (or the search results), sorted. */
    val grid: List<LibraryCard> = emptyList(),
    val totalCount: Int = 0,
) {
    val searching: Boolean get() = query.isNotBlank()
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val auth: AuthRepository,
    private val library: LibraryRepository,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val query = MutableStateFlow("")
    private val sort = MutableStateFlow(LibrarySort.RecentlyAdded)

    /** For the account button's initial and menu. */
    val accountEmail: String? = auth.account?.email

    val ui: StateFlow<HomeUi> = combine(library.state, query, sort) { lib, q, s ->
        val searching = q.isNotBlank()
        val continueWatching = LibraryOrdering.continueWatching(lib.cards)
        HomeUi(
            loaded = lib.loaded,
            refreshing = lib.refreshing,
            error = lib.error,
            offline = lib.error != null && lib.cards.isNotEmpty(),
            query = q,
            sort = s,
            hero = if (searching) null else continueWatching.firstOrNull() ?: lib.cards.firstOrNull { it.file.isVideo },
            continueWatching = if (searching) emptyList() else continueWatching,
            favorites = if (searching) emptyList() else LibraryOrdering.favorites(lib.cards),
            grid = LibraryOrdering.sort(lib.cards.filter { it.matches(q) }, s),
            totalCount = lib.cards.size,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUi())

    init {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { prefs.getString(KEY_SORT, null) }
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

    fun signOut() {
        viewModelScope.launch {
            // Library first: signing out leaves this screen, which cancels this scope.
            library.clear()
            auth.signOut()
        }
    }

    private companion object {
        const val KEY_SORT = "library_sort"
    }
}
