package com.linkcloud.player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.auth.AuthState
import com.linkcloud.player.data.library.LiveEvents
import com.linkcloud.player.ui.home.HomeScreen
import com.linkcloud.player.ui.login.LoginScreen
import com.linkcloud.player.ui.player.PlayerScreen
import com.linkcloud.player.ui.trash.TrashScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable object LoginRoute
@Serializable object HomeRoute
@Serializable object TrashRoute

/** @param startMs where to start (0 = from the beginning). */
@Serializable data class PlayerRoute(val fileId: Int, val title: String, val startMs: Long)

@HiltViewModel
class AppViewModel @Inject constructor(auth: AuthRepository, private val live: LiveEvents) : ViewModel() {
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
 */
@Composable
fun AppNavHost(vm: AppViewModel = hiltViewModel()) {
    val auth by vm.authState.collectAsStateWithLifecycle()
    if (auth == AuthState.Starting) {
        // Reading the saved session takes a few milliseconds: show the plain background.
        Box(Modifier.fillMaxSize())
        return
    }
    val nav = rememberNavController()
    // Chosen once; later changes navigate (below).
    val start = remember { if (auth is AuthState.SignedIn) HomeRoute else LoginRoute }

    LaunchedEffect(auth) { followAuth(nav, auth) }

    // Signed in and on screen: listen for library changes. Off screen, or
    // signed out: no connection.
    LifecycleStartEffect(auth is AuthState.SignedIn) {
        if (auth is AuthState.SignedIn) vm.startLive()
        onStopOrDispose { vm.stopLive() }
    }

    NavHost(navController = nav, startDestination = start) {
        composable<LoginRoute> { LoginScreen() }
        composable<HomeRoute> {
            HomeScreen(
                onPlay = { card, startMs -> nav.navigate(PlayerRoute(card.id, card.headline, startMs)) },
                onOpenTrash = { nav.navigate(TrashRoute) },
            )
        }
        composable<TrashRoute> {
            TrashScreen(onBack = { nav.popBackStack() })
        }
        composable<PlayerRoute> {
            PlayerScreen(onBack = { nav.popBackStack() })
        }
    }
}

private fun followAuth(nav: NavHostController, auth: AuthState) {
    val onLogin = nav.currentDestination?.hasRoute<LoginRoute>() == true
    when {
        auth is AuthState.SignedIn && onLogin -> nav.navigate(HomeRoute) { popUpTo(nav.graph.id) { inclusive = true } }
        auth is AuthState.SignedOut && !onLogin -> nav.navigate(LoginRoute) { popUpTo(nav.graph.id) { inclusive = true } }
    }
}
