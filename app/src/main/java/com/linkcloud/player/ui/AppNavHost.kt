package com.linkcloud.player.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.linkcloud.player.ui.spike.SpikeLibraryScreen
import com.linkcloud.player.ui.spike.SpikeLoginScreen
import com.linkcloud.player.ui.spike.SpikePlayerScreen
import kotlinx.serialization.Serializable

@Serializable object LoginRoute
@Serializable object LibraryRoute

/** @param hw hardware decoding on/off (Phase 0 test switch). */
@Serializable data class PlayerRoute(val fileId: Int, val title: String, val startMs: Long, val hw: Boolean)

@Composable
fun AppNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = LoginRoute) {
        composable<LoginRoute> {
            SpikeLoginScreen(onSignedIn = {
                nav.navigate(LibraryRoute) { popUpTo(LoginRoute) { inclusive = true } }
            })
        }
        composable<LibraryRoute> {
            SpikeLibraryScreen(
                onPlay = { nav.navigate(it) },
                onSignInAgain = { nav.navigate(LoginRoute) { popUpTo(LibraryRoute) { inclusive = true } } },
            )
        }
        composable<PlayerRoute> {
            SpikePlayerScreen(onBack = { nav.popBackStack() })
        }
    }
}
