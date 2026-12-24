package com.linkcloud.player.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LibraryEntry
import com.linkcloud.player.data.library.LibrarySort
import com.linkcloud.player.data.library.SeriesCard
import com.linkcloud.player.data.library.TitleParser
import com.linkcloud.player.ui.downloads.rememberDownloadStarter
import com.linkcloud.player.ui.player.LocalMiniPlayerInset
import com.linkcloud.player.ui.theme.Accent
import com.linkcloud.player.ui.theme.Background
import com.linkcloud.player.ui.theme.TextMuted
import com.linkcloud.player.ui.theme.TextPrimary
import com.linkcloud.player.ui.theme.TextSecondary
import kotlinx.coroutines.launch

private val SidePadding = 16.dp
private val TopBarHeight = 56.dp
/** Continue Watching tiles shown before "Show all". */
private const val CONTINUE_PREVIEW = 3

/**
 * Home: hero, Continue Watching, My List, and the "My Library" grid, with
 * search, sort and pull to refresh (the Windows app's LibraryView, laid out
 * for a phone). The hero runs under the status bar; the top bar floats over
 * it and turns solid as the page scrolls. Episodes of a show are one card,
 * which opens the show's page ([SeriesPage]) in place of the list.
 *
 * @param onPlay opens the player at a position (0 = from the start).
 * @param covered the full-size player is on top: Back is the player's.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onPlay: (LibraryCard, startMs: Long) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenDownloads: () -> Unit,
    covered: Boolean = false,
    vm: HomeViewModel = hiltViewModel(),
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shares by vm.shares.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Card actions (long-press) and the sheets / dialogs they open.
    var actionsFor by remember { mutableStateOf<LibraryCard?>(null) }
    var detailsFor by remember { mutableStateOf<LibraryCard?>(null) }
    var renameFor by remember { mutableStateOf<LibraryCard?>(null) }
    var shareFor by remember { mutableStateOf<LibraryCard?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var showAllContinue by rememberSaveable { mutableStateOf(false) }
    var resumeFor by remember { mutableStateOf<LibraryCard?>(null) }
    var seriesActionsFor by remember { mutableStateOf<SeriesCard?>(null) }
    // The open show's page (null = the library) and its season tab.
    var openSeriesKey by rememberSaveable { mutableStateOf<String?>(null) }
    var openSeason by rememberSaveable { mutableStateOf<Int?>(null) }
    // "Rename series": the key the open page moves to once the new name is saved (and back, on Undo).
    var followSeriesKey by rememberSaveable { mutableStateOf<String?>(null) }
    val openShow = openSeriesKey?.let { key -> ui.series[key] ?: followSeriesKey?.let { ui.series[it] } }
    var editEpisodeFor by remember { mutableStateOf<LibraryCard?>(null) }
    var groupFor by remember { mutableStateOf<List<LibraryCard>?>(null) }
    var renameSeriesFor by remember { mutableStateOf<SeriesCard?>(null) }
    val shownSeason = openShow?.let { show -> openSeason?.takeIf { it in show.seasons } ?: show.nextUp.episode?.seasonNumber ?: 1 }
    val startDownload = rememberDownloadStarter()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val pullState = rememberPullToRefreshState()
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // The mini player, while it is open, counts as part of the bottom edge.
    val navBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalMiniPlayerInset.current

    // Also when the player on top closes or shrinks.
    LifecycleStartEffect(covered) {
        if (!covered) vm.onScreenStarted()
        onStopOrDispose { }
    }

    fun closeSearch() {
        searchOpen = false
        vm.setQuery("")
    }
    fun openSeries(show: SeriesCard) {
        openSeason = show.nextUp.episode?.seasonNumber
        openSeriesKey = show.key
        followSeriesKey = null
    }
    // Renamed here: the page follows. Its last episode was deleted, or it was
    // ungrouped or renamed on another device: back to the library.
    LaunchedEffect(ui.loaded, openSeriesKey, openShow?.key) {
        val shown = openShow?.key
        if (ui.loaded && openSeriesKey != null && shown != openSeriesKey) {
            followSeriesKey = if (shown != null) openSeriesKey else null
            openSeriesKey = shown
        }
    }
    BackHandler(enabled = !covered && searchOpen && openShow == null && !ui.selecting) { closeSearch() }
    BackHandler(enabled = !covered && openShow != null && !ui.selecting) { openSeriesKey = null }
    BackHandler(enabled = !covered && ui.selecting) { vm.clearSelection() }

    // Snackbars (with Undo after a delete) and the share sheet.
    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                is HomeEvent.Message -> scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(
                        event.text,
                        actionLabel = if (event.canUndo) "Undo" else null,
                        duration = if (event.canUndo) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        event.undoTrash?.let { vm.undoTrash(it) }
                        event.undoSeries?.let { vm.undoSeries(it) }
                    }
                }
                is HomeEvent.Share -> context.openShareSheet(event)
            }
        }
    }

    fun play(card: LibraryCard, startMs: Long) {
        if (card.file.isPlayable) onPlay(card, startMs)
        else scope.launch { snackbar.showSnackbar("This type of file can't be played.") }
    }
    val playFromResume: (LibraryCard) -> Unit = { card -> play(card, if (card.isResumable) card.positionMs else 0L) }
    // A card with a resume point asks first: "Resume from 42:10" / "Start over".
    val openCard: (LibraryCard) -> Unit = { card -> if (card.isResumable && card.file.isPlayable) resumeFor = card else play(card, 0L) }
    // While selecting, a tap (or long-press) adds or removes a card instead.
    val onCardClick: (LibraryCard) -> Unit = { card -> if (ui.selecting) vm.toggleSelected(card) else openCard(card) }
    val onCardLongClick: (LibraryCard) -> Unit = { card -> if (ui.selecting) vm.toggleSelected(card) else actionsFor = card }
    val onShowClick: (SeriesCard) -> Unit = { show -> if (ui.selecting) vm.toggleSelected(show) else openSeries(show) }
    val onShowLongClick: (SeriesCard) -> Unit = { show -> if (ui.selecting) vm.toggleSelected(show) else seriesActionsFor = show }
    val continueClick: (LibraryCard) -> Unit = { card -> if (ui.selecting) vm.toggleSelected(card) else playFromResume(card) }

    val showHero = ui.hero != null && !searchOpen
    // Solid top bar once the hero has scrolled away (or when there is no hero).
    val density = LocalDensity.current
    val scrolled by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > with(density) { 120.dp.toPx() } }
    }
    val barAlpha by animateFloatAsState(if (!showHero || scrolled || searchOpen || ui.selecting) 1f else 0f, label = "topBar")

    Box(Modifier.fillMaxSize().background(Background)) {
        if (openShow != null && shownSeason != null) {
            SeriesPage(
                show = openShow,
                season = shownSeason,
                onSeason = { openSeason = it },
                selection = ui.selection,
                onBack = { openSeriesKey = null },
                onPlay = { playFromResume(openShow.nextUp) },
                onStartOver = { play(openShow.nextUp, 0L) },
                onMore = { seriesActionsFor = openShow },
                onEpisodeClick = onCardClick,
                onEpisodeLongClick = onCardLongClick,
            )
        } else PullToRefreshBox(
            isRefreshing = ui.refreshing && ui.loaded,
            onRefresh = vm::refresh,
            state = pullState,
            modifier = Modifier.fillMaxSize(),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = ui.refreshing && ui.loaded,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = statusBar + TopBarHeight),
                )
            },
        ) {
            when {
                !ui.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Accent)
                }
                ui.totalCount == 0 && ui.error != null -> ErrorState(ui.error!!, onRetry = vm::refresh)
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    state = gridState,
                    contentPadding = PaddingValues(
                        start = SidePadding,
                        end = SidePadding,
                        top = if (showHero) 0.dp else statusBar + TopBarHeight + 8.dp,
                        bottom = navBar + 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (showHero) {
                        val hero = ui.hero!!
                        fullWidth("hero") {
                            Hero(
                                hero,
                                onPlay = { playFromResume(hero) },
                                onStartOver = { play(hero, 0L) },
                                topInset = statusBar,
                                modifier = Modifier.fullBleed(SidePadding).padding(bottom = 20.dp),
                            )
                        }
                    }
                    if (ui.offline) fullWidth("offline") { OfflineBanner(ui.error.orEmpty(), onRetry = vm::refresh) }
                    if (ui.continueWatching.isNotEmpty()) {
                        // Stacked full-width tiles: easy to read and tap on a phone,
                        // and clearly different from the library's video cards.
                        val all = ui.continueWatching
                        val shown = when {
                            ui.continueFolded -> emptyList()
                            showAllContinue -> all
                            else -> all.take(CONTINUE_PREVIEW)
                        }
                        fullWidth("continue-title") {
                            ContinueHeader(all.size, folded = ui.continueFolded, onToggle = vm::toggleContinueFolded)
                        }
                        shown.forEach { card ->
                            fullWidth("continue-${card.id}") {
                                Selectable(card.id in ui.selection) {
                                    ContinueTile(
                                        card,
                                        onClick = { continueClick(card) },
                                        onLongClick = { onCardLongClick(card) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        if (all.size > CONTINUE_PREVIEW && !ui.continueFolded) {
                            fullWidth("continue-more") {
                                TextButton(onClick = { showAllContinue = !showAllContinue }) {
                                    Text(
                                        if (showAllContinue) "Show less" else "Show all (${all.size})",
                                        color = TextSecondary,
                                    )
                                }
                            }
                        }
                        fullWidth("continue-gap") { Spacer(Modifier.height(10.dp)) }
                    }
                    if (ui.favorites.isNotEmpty()) {
                        fullWidth("favorites") {
                            Section("My List") {
                                items(ui.favorites, key = { it.id }) {
                                    Selectable(it.id in ui.selection) {
                                        VideoCard(
                                            it,
                                            onClick = { onCardClick(it) },
                                            onLongClick = { onCardLongClick(it) },
                                            modifier = Modifier.width(200.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    fullWidth("library-header") {
                        LibraryHeader(
                            title = when {
                                ui.searching -> "Results for \"${ui.query.trim()}\""
                                ui.onlyDownloaded -> "Downloaded"
                                else -> "My Library"
                            },
                            count = ui.grid.size,
                            sort = ui.sort,
                            onSort = vm::setSort,
                            onlyDownloaded = ui.onlyDownloaded,
                            onOnlyDownloaded = vm::toggleOnlyDownloaded,
                        )
                    }
                    if (ui.grid.isEmpty()) {
                        fullWidth("empty") {
                            Text(
                                if (ui.searching) "No titles match your search."
                                else if (ui.onlyDownloaded) "Nothing downloaded yet. Long-press a video to download it."
                                else "Your library is empty. Files you add on the server show up here.",
                                color = TextMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                            )
                        }
                    }
                    items(ui.grid, key = { it.key }) { entry ->
                        Selectable(entry.cards.all { it.id in ui.selection }) {
                            when (entry) {
                                is LibraryEntry.Single -> VideoCard(
                                    entry.card,
                                    onClick = { onCardClick(entry.card) },
                                    onLongClick = { onCardLongClick(entry.card) },
                                )
                                is LibraryEntry.Show -> ShowCard(
                                    entry.series,
                                    onClick = { onShowClick(entry.series) },
                                    onLongClick = { onShowLongClick(entry.series) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating top bar (a show's page has its own, except while selecting).
        if (openShow == null || ui.selecting) Box(
            Modifier
                .fillMaxWidth()
                .background(Background.copy(alpha = barAlpha))
                .then(
                    if (barAlpha < 1f) Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))
                    else Modifier,
                )
                .statusBarsPadding()
                .height(TopBarHeight),
        ) {
            when {
                ui.selecting -> SelectionBar(
                    count = ui.selection.size,
                    onClose = vm::clearSelection,
                    onFavorite = vm::favoriteSelected,
                    onWatched = vm::watchedSelected,
                    onDelete = vm::trashSelected,
                    onDownload = { startDownload(vm::downloadSelected) },
                    onGroup = { groupFor = vm.selectedVideos() },
                    onSelectAll = {
                        vm.selectAll(
                            if (openShow != null && shownSeason != null) openShow.season(shownSeason)
                            else ui.grid.flatMap { it.cards },
                        )
                    },
                )
                searchOpen -> SearchField(query = ui.query, onQueryChange = vm::setQuery, onClose = ::closeSearch)
                else -> TopBar(
                    email = vm.accountEmail,
                    onSearch = { searchOpen = true },
                    onRefresh = vm::refresh,
                    onDownloads = onOpenDownloads,
                    onTrash = onOpenTrash,
                    onSignOut = vm::signOut,
                )
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = navBar))
    }

    resumeFor?.let { card ->
        ResumeSheet(
            card = card,
            onResume = {
                resumeFor = null
                play(card, card.positionMs)
            },
            onStartOver = {
                resumeFor = null
                play(card, 0L)
            },
            onDismiss = { resumeFor = null },
        )
    }

    actionsFor?.let { card ->
        CardActionsSheet(
            card = card,
            actions = CardActions(
                play = { playFromResume(card) },
                playFromStart = { play(card, 0L) },
                toggleFavorite = { vm.toggleFavorite(card) },
                setWatched = { vm.setWatched(card, it) },
                removeFromContinue = { vm.removeFromContinueWatching(card) },
                download = { startDownload { vm.download(listOf(card)) } },
                removeDownload = { vm.removeDownload(card) },
                share = { shareFor = card },
                details = {
                    vm.loadShares(card.id)
                    detailsFor = card
                },
                rename = { renameFor = card },
                delete = { vm.trash(listOf(card.id)) },
                select = { vm.toggleSelected(card) },
                openSeries = card.episode?.let { ui.series[it.seriesKey] }
                    ?.takeIf { openShow == null }
                    ?.let { show -> { openSeries(show) } },
                editEpisode = { editEpisodeFor = card },
                removeFromSeries = { vm.removeFromSeries(card) },
            ),
            onDismiss = { actionsFor = null },
        )
    }
    seriesActionsFor?.let { show ->
        SeriesActionsSheet(
            show = show,
            actions = SeriesActions(
                play = { playFromResume(show.nextUp) },
                playFromStart = { play(show.nextUp, 0L) },
                open = if (openShow == null) ({ openSeries(show) }) else null,
                setFavorite = { vm.setSeriesFavorite(show, it) },
                setWatched = { vm.setSeriesWatched(show, it) },
                download = { startDownload { vm.download(show.episodes) } },
                select = { vm.toggleSelected(show) },
                rename = { renameSeriesFor = show },
                ungroup = { vm.ungroupSeries(show) },
                delete = { vm.trash(show.episodes.map { it.id }) },
            ),
            onDismiss = { seriesActionsFor = null },
        )
    }
    editEpisodeFor?.let { card ->
        EpisodeDialog(
            card = card,
            series = ui.series,
            onSave = { name, season, episode -> vm.setEpisode(card, name, season, episode) },
            onReset = { vm.resetSeries(card) },
            onDismiss = { editEpisodeFor = null },
        )
    }
    groupFor?.let { videos ->
        GroupSeriesDialog(
            videos,
            onSave = { name, season -> vm.groupAsSeries(videos, name, season) },
            onDismiss = { groupFor = null },
        )
    }
    renameSeriesFor?.let { show ->
        RenameSeriesDialog(
            show,
            onSave = { name ->
                followSeriesKey = TitleParser.seriesKey(name)
                vm.renameSeries(show, name)
            },
            onDismiss = { renameSeriesFor = null },
        )
    }
    detailsFor?.let { card ->
        DetailsSheet(
            card = card,
            shares = shares,
            onRevoke = vm::revokeShare,
            onShare = { shareFor = card },
            onDismiss = { detailsFor = null },
        )
    }
    renameFor?.let { card ->
        RenameDialog(card, onRename = { vm.rename(card, it) }, onDismiss = { renameFor = null })
    }
    shareFor?.let { card ->
        ShareDialog(card, onCreate = { seconds, download -> vm.createShare(card, seconds, download) }, onDismiss = { shareFor = null })
    }
}

internal fun Context.openShareSheet(event: HomeEvent.Share) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, event.subject)
        .putExtra(Intent.EXTRA_TEXT, event.text)
    startActivity(Intent.createChooser(send, "Share link"))
}

/** A card with a red outline and a tick while it is selected. */
@Composable
internal fun Selectable(selected: Boolean, content: @Composable () -> Unit) {
    Box {
        content()
        if (selected) {
            Box(Modifier.matchParentSize().border(3.dp, Accent, RoundedCornerShape(6.dp)))
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = "Selected",
                tint = Accent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** Lets a grid item ignore the grid's side padding and run to the screen edges. */
private fun Modifier.fullBleed(side: Dp): Modifier = layout { measurable, constraints ->
    val extra = (side * 2).roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra),
    )
    layout(constraints.maxWidth, placeable.height) { placeable.place(-side.roundToPx(), 0) }
}

@Composable
private fun SectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextPrimary, modifier = modifier)
}

/** "Continue Watching 5 ⌃": a tap folds the section away, or opens it again. */
@Composable
private fun ContinueHeader(count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (folded) "Show" else "Hide", onClick = onToggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionTitle("Continue Watching")
        Text("  $count", fontSize = 14.sp, color = TextMuted, modifier = Modifier.weight(1f))
        Icon(
            if (folded) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
            contentDescription = if (folded) "Folded" else "Open",
            tint = TextSecondary,
        )
    }
}

/** A titled row that scrolls sideways, edge to edge. */
@Composable
private fun Section(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.fullBleed(SidePadding).padding(bottom = 18.dp)) {
        SectionTitle(title, Modifier.padding(horizontal = SidePadding))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(start = SidePadding, end = SidePadding, top = 10.dp),
            content = content,
        )
    }
}

@Composable
private fun TopBar(
    email: String?,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    onDownloads: () -> Unit,
    onTrash: () -> Unit,
    onSignOut: () -> Unit,
) {
    Row(Modifier.fillMaxSize().padding(start = SidePadding, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "LINK CLOUD",
            fontSize = 22.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
            color = Accent,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSearch) { Icon(Icons.Default.Search, contentDescription = "Search", tint = Color.White) }
        AccountMenu(email, onRefresh, onDownloads, onTrash, onSignOut)
    }
}

/** The red square with the account's initial (as on Windows); opens Refresh / Downloads / Trash / Sign out. */
@Composable
private fun AccountMenu(
    email: String?,
    onRefresh: () -> Unit,
    onDownloads: () -> Unit,
    onTrash: () -> Unit,
    onSignOut: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .padding(10.dp)
                .size(30.dp)
                .background(Accent, RoundedCornerShape(4.dp))
                .clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                email?.firstOrNull()?.uppercase() ?: "?",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = Color.White,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (email != null) {
                Text(email, fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                HorizontalDivider()
            }
            DropdownMenuItem(
                text = { Text("Refresh") },
                leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                onClick = { open = false; onRefresh() },
            )
            DropdownMenuItem(
                text = { Text("Downloads") },
                leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                onClick = { open = false; onDownloads() },
            )
            DropdownMenuItem(
                text = { Text("Trash") },
                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                onClick = { open = false; onTrash() },
            )
            DropdownMenuItem(
                text = { Text("Sign out") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null) },
                onClick = { open = false; onSignOut() },
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The field owns its text; every change goes to the search.
    val state = rememberTextFieldState(query)
    val onChange by rememberUpdatedState(onQueryChange)
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { onChange(it) }
    }
    Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search", tint = Color.White)
        }
        Row(
            Modifier
                .weight(1f)
                .height(40.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                if (state.text.isEmpty()) Text("Titles, languages", color = TextMuted, fontSize = 15.sp)
                BasicTextField(
                    state = state,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (state.text.isNotEmpty()) {
                IconButton(onClick = { state.clearText() }) {
                    Icon(Icons.Default.Clear, contentDescription = "Clear", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun LibraryHeader(
    title: String,
    count: Int,
    sort: LibrarySort,
    onSort: (LibrarySort) -> Unit,
    onlyDownloaded: Boolean,
    onOnlyDownloaded: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        SectionTitle(title, Modifier.weight(1f, fill = false))
        Text("  $count", fontSize = 14.sp, color = TextMuted, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) {
                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(sort.label, color = TextSecondary, fontSize = 13.sp)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                LibrarySort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            onSort(option)
                            open = false
                        },
                        trailingIcon = { if (option == sort) Icon(Icons.Default.Check, contentDescription = "Selected") },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Only downloaded") },
                    onClick = {
                        onOnlyDownloaded()
                        open = false
                    },
                    trailingIcon = { if (onlyDownloaded) Icon(Icons.Default.Check, contentDescription = "On") },
                )
            }
        }
    }
}

@Composable
private fun OfflineBanner(error: String, onRetry: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
            .padding(start = 12.dp),
    ) {
        Icon(Icons.Default.CloudOff, contentDescription = null, modifier = Modifier.size(18.dp), tint = TextSecondary)
        Spacer(Modifier.width(10.dp))
        Text("$error Showing your saved library.", fontSize = 12.sp, color = TextSecondary, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text("Retry", color = Accent) }
    }
}

@Composable
private fun ErrorState(message: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.CloudOff, contentDescription = null, modifier = Modifier.size(44.dp), tint = TextSecondary)
        Text(message, textAlign = TextAlign.Center, color = TextSecondary)
        Button(onClick = onRetry) { Text("Retry") }
    }
}
