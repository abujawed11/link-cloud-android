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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.auth.AuthState
import com.linkcloud.player.ui.home.HomeScreen
import com.linkcloud.player.ui.login.LoginScreen
import com.linkcloud.player.ui.spike.SpikePlayerScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable object LoginRoute
@Serializable object HomeRoute

/** @param hw hardware decoding on/off (on by default since Phase 0; a setting in Phase 7). */
@Serializable data class PlayerRoute(val fileId: Int, val title: String, val startMs: Long, val hw: Boolean = true)

@HiltViewModel
class AppViewModel @Inject constructor(auth: AuthRepository) : ViewModel() {
    val authState: StateFlow<AuthState> = auth.state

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

    NavHost(navController = nav, startDestination = start) {
        composable<LoginRoute> { LoginScreen() }
        composable<HomeRoute> {
            HomeScreen(onPlay = { card, startMs -> nav.navigate(PlayerRoute(card.id, card.title, startMs)) })
        }
        composable<PlayerRoute> {
            SpikePlayerScreen(onBack = { nav.popBackStack() })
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
