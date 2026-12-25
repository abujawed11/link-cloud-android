package com.linkcloud.player.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.auth.AuthState
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.download.DownloadStatus
import com.linkcloud.player.data.library.LibraryCard
import com.linkcloud.player.data.library.LiveEvents
import com.linkcloud.player.ui.downloads.DownloadsScreen
import com.linkcloud.player.ui.downloads.LocalDownloads
import com.linkcloud.player.ui.home.HomeScreen
import com.linkcloud.player.ui.login.LoginScreen
import com.linkcloud.player.ui.player.LocalMiniPlayerInset
import com.linkcloud.player.ui.player.MiniPlayerHeight
import com.linkcloud.player.ui.player.MiniPlayerMargin
import com.linkcloud.player.ui.player.MiniPlayerWidth
import com.linkcloud.player.ui.player.PlayerScreen
import com.linkcloud.player.ui.player.rememberIsInPictureInPicture
import com.linkcloud.player.ui.trash.TrashScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable object LoginRoute
@Serializable object HomeRoute
@Serializable object TrashRoute
@Serializable object DownloadsRoute

/** The player's layer with no video open. */
@Serializable object NoPlayerRoute

/** @param startMs where to start (0 = from the beginning). */
@Serializable data class PlayerRoute(val fileId: Int, val title: String, val startMs: Long)

@HiltViewModel
class AppViewModel @Inject constructor(
    auth: AuthRepository,
    private val live: LiveEvents,
    downloads: DownloadRepository,
) : ViewModel() {
    val downloads: StateFlow<Map<Int, DownloadStatus>> =
        downloads.statuses.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val authState: StateFlow<AuthState> = auth.state

    /** Live library updates while the app is on screen (PLAN.md Phase 5). */
    fun startLive() = live.start()

    fun stopLive() = live.stop()

    init {
        viewModelScope.launch { auth.restore() }
    }
}

/**
 * Login ⇄ library follows [AuthState]: signing in opens the library, and a
 * session that ends (Sign out, or expired and not renewable) returns to the
 * login screen from wherever the user is.
 *
 * The player is a layer of its own over the library, with its own NavHost, so
 * it can shrink to the mini player and keep playing while the library is
 * browsed. That NavHost only ever holds one entry ([NoPlayerRoute] or a
 * [PlayerRoute]); replacing it closes the video that was open.
 */
@Composable
fun AppNavHost(vm: AppViewModel = hiltViewModel()) {
    val auth by vm.authState.collectAsStateWithLifecycle()
    if (auth == AuthState.Starting) {
        // Reading the saved session takes a few milliseconds: show the plain background.
        Box(Modifier.fillMaxSize())
        return
    }
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    // Chosen once; later changes navigate (below).
    val start = remember { if (auth is AuthState.SignedIn) HomeRoute else LoginRoute }

    val playerNav = rememberNavController()
    val playerEntry by playerNav.currentBackStackEntryAsState()
    val playerOpen = playerEntry?.destination?.hasRoute<PlayerRoute>() == true
    // Which entry of playerNav is full size; any other is (in) the mini player. Not
    // a plain "mini" flag: a video being replaced stays composed for a moment, and
    // must not grow and grab the orientation and system bars on its way out.
    var fullEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val inPip = rememberIsInPictureInPicture()
    // The controller's own current entry: playerEntry can be a frame behind it, and picking
    // another video on the player's page would flash the mini player for that frame.
    val currentPlayerId = playerNav.currentBackStackEntry?.id
    val showMini = playerOpen && currentPlayerId != fullEntryId && !inPip // Android's small window shows the video alone
    val covered = playerOpen && !showMini
    val focus = LocalFocusManager.current

    fun showInPlayer(route: Any) = playerNav.navigate(route) { popUpTo(playerNav.graph.id) { inclusive = true } }

    fun openPlayer(route: PlayerRoute) {
        focus.clearFocus() // the search box's keyboard
        // The video in the mini player, picked again to go on watching: just bring it back.
        val open = playerNav.currentBackStackEntry?.takeIf { it.destination.hasRoute<PlayerRoute>() }?.toRoute<PlayerRoute>()
        if (open?.fileId != route.fileId || route.startMs <= 0) showInPlayer(route)
        fullEntryId = playerNav.currentBackStackEntry?.id
    }

    fun openPlayer(card: LibraryCard, startMs: Long) = openPlayer(PlayerRoute(card.id, card.headline, startMs))

    /** From where it was left, if it was. */
    fun goOn(card: LibraryCard) = openPlayer(card, if (card.isResumable) card.positionMs else 0L)

    fun closePlayer() = showInPlayer(NoPlayerRoute)

    LaunchedEffect(auth) {
        if (auth is AuthState.SignedOut && playerOpen) closePlayer()
        followAuth(nav, auth)
    }

    // Signed in and on screen: listen for library changes. Off screen, or
    // signed out: no connection.
    LifecycleStartEffect(auth is AuthState.SignedIn) {
        if (auth is AuthState.SignedIn) vm.startLive()
        onStopOrDispose { vm.stopLive() }
    }

    Box(Modifier.fillMaxSize()) {
        val inset = if (showMini) MiniPlayerHeight + MiniPlayerMargin else 0.dp
        CompositionLocalProvider(LocalMiniPlayerInset provides inset, LocalDownloads provides downloads) {
            NavHost(navController = nav, startDestination = start, modifier = Modifier.hiddenWhile(covered)) {
                composable<LoginRoute> { LoginScreen() }
                composable<HomeRoute> {
                    HomeScreen(
                        onPlay = { card, startMs -> openPlayer(card, startMs) },
                        onOpenTrash = { nav.navigate(TrashRoute) },
                        onOpenDownloads = { nav.navigate(DownloadsRoute) },
                        covered = covered,
                    )
                }
                composable<TrashRoute> {
                    TrashScreen(onBack = { nav.popBackStack() })
                }
                composable<DownloadsRoute> {
                    DownloadsScreen(onBack = { nav.popBackStack() }, onPlay = { goOn(it) })
                }
            }
        }

        // Small also just after the mini player closes, not only while showMini: the closed video
        // stays composed for a moment, and would cover the whole screen in black for that long.
        Box(
            if (fullEntryId == null && !inPip) {
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(MiniPlayerMargin)
                    .size(MiniPlayerWidth, MiniPlayerHeight)
            } else {
                Modifier.fillMaxSize()
            },
        ) {
            NavHost(
                navController = playerNav,
                startDestination = NoPlayerRoute,
                modifier = Modifier.fillMaxSize(),
                // At once: a fade would hold on to the old video (and its sound) for its length.
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
            ) {
                composable<NoPlayerRoute> { }
                composable<PlayerRoute> { entry ->
                    CompositionLocalProvider(LocalDownloads provides downloads) {
                        PlayerScreen(
                            mini = entry.id != fullEntryId,
                            onBack = ::closePlayer,
                            onMinimize = { fullEntryId = null },
                            onExpand = { focus.clearFocus(); fullEntryId = entry.id },
                            onPlay = { goOn(it) },
                        )
                    }
                }
            }
        }
    }
}

private class LastConstraints(var value: Constraints? = null)

/**
 * Keeps the library alive under the full-size player without drawing it or
 * letting it be touched. It also keeps the size it had, so the player's
 * landscape doesn't reflow the grid and lose the scroll position.
 */
@Composable
private fun Modifier.hiddenWhile(hidden: Boolean): Modifier {
    val last = remember { LastConstraints() }
    return layout { measurable, constraints ->
        if (!hidden || last.value == null) last.value = constraints
        val placeable = measurable.measure(last.value ?: constraints)
        layout(constraints.maxWidth, constraints.maxHeight) { if (!hidden) placeable.place(0, 0) }
    }
}

private fun followAuth(nav: NavHostController, auth: AuthState) {
    val onLogin = nav.currentDestination?.hasRoute<LoginRoute>() == true
    when {
        auth is AuthState.SignedIn && onLogin -> nav.navigate(HomeRoute) { popUpTo(nav.graph.id) { inclusive = true } }
        auth is AuthState.SignedOut && !onLogin -> nav.navigate(LoginRoute) { popUpTo(nav.graph.id) { inclusive = true } }
    }
}
