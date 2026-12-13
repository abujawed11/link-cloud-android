package com.linkcloud.player.data.auth

import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.core.net.SessionCookieJar
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Who is signed in where. [key] names the account's local data (library snapshot). */
data class Account(val serverUrl: String, val email: String) {
    val key: String get() = "$serverUrl|${email.lowercase()}"
}

sealed interface AuthState {
    /** Reading the saved session at start-up. */
    data object Starting : AuthState

    /** @param message why (session expired and could not be renewed), or null. */
    data class SignedOut(val message: String? = null) : AuthState

    data class SignedIn(val account: Account) : AuthState
}

/**
 * Sign-in, the saved session, and silent re-login (the Windows app's
 * LoginView auto-login + TryRenewSessionAsync).
 *
 * With "Remember me" the cookie and the login are kept encrypted, so the app
 * opens straight to the library after a restart. When the server answers 401
 * (the JWT expired), [authorized] signs in again once with the saved login and
 * retries; only if that is impossible does the app return to the login screen.
 * Being offline never signs anyone out.
 */
@Singleton
class AuthRepository @Inject constructor(
    private val api: ApiClient,
    private val cookies: SessionCookieJar,
    private val sessions: SessionStore,
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.Starting)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val renewLock = Mutex()
    @Volatile private var lastRenewAt = 0L

    val account: Account? get() = (_state.value as? AuthState.SignedIn)?.account

    /** At start-up: a remembered session signs in at once (checked by the first request). */
    suspend fun restore() {
        if (_state.value != AuthState.Starting) return
        val saved = sessions.load()
        if (saved == null || !saved.remembered) {
            _state.value = AuthState.SignedOut()
            return
        }
        try {
            api.useServer(saved.serverUrl)
        } catch (e: ApiException) {
            _state.value = AuthState.SignedOut()
            return
        }
        cookies.persist = true
        _state.value = AuthState.SignedIn(Account(normalize(saved.serverUrl), saved.email))
        AppLog.write("app.log", "restored saved session")
    }

    /** What to fill the login form with (the password only if it was remembered). */
    suspend fun savedLogin(): SavedSession? = sessions.load()

    /** Throws [ApiException] (server said no) or an IOException (server unreachable). */
    suspend fun login(server: String, email: String, password: String, remember: Boolean) {
        val user = api.login(server, email, password)
        val serverUrl = normalize(server)
        cookies.persist = remember
        sessions.save(SavedSession(serverUrl, email.trim(), password.takeIf { remember }))
        lastRenewAt = System.currentTimeMillis()
        _state.value = AuthState.SignedIn(Account(serverUrl, email.trim()))
        AppLog.write("app.log", "signed in (user ${user.id}, remember=$remember)")
    }

    /**
     * Runs a server call; on 401 signs in again once with the saved login and
     * runs it again. If the session can't be renewed, the app goes back to the
     * login screen and the 401 is rethrown.
     */
    suspend fun <T> authorized(block: suspend () -> T): T {
        try {
            return block()
        } catch (e: ApiException) {
            if (!e.isUnauthorized) throw e
            if (!renew()) {
                expire()
                throw e
            }
        }
        return block()
    }

    /**
     * True if the session works again: still valid (another call already
     * renewed it), or signed in again with the saved login. False if that's
     * impossible (nothing remembered, password changed). Network errors are
     * thrown, so being offline doesn't sign anyone out.
     */
    suspend fun renew(): Boolean = renewLock.withLock {
        // Several requests failing together share one renewal.
        if (System.currentTimeMillis() - lastRenewAt < 10_000 && api.me() != null) return@withLock true
        val saved = sessions.load()
        val account = account
        if (saved == null || !saved.remembered || account == null || normalize(saved.serverUrl) != account.serverUrl) {
            AppLog.write("app.log", "session expired; no saved login to renew it")
            return@withLock false
        }
        try {
            api.login(saved.serverUrl, saved.email, saved.password!!)
            lastRenewAt = System.currentTimeMillis()
            AppLog.write("app.log", "session expired; signed in again")
            true
        } catch (e: ApiException) {
            val code = e.statusCode
            if (code == 400 || code == 401 || code == 403) {
                AppLog.write("app.log", "silent sign-in refused ($code): ${e.message}")
                false
            } else {
                throw e // 429 / 5xx: the server is busy, not the password wrong
            }
        }
    }

    suspend fun signOut() {
        api.logout()
        cookies.clear()
        cookies.persist = false
        sessions.forgetPassword()
        api.forgetServer()
        _state.value = AuthState.SignedOut()
        AppLog.write("app.log", "signed out")
    }

    private fun expire() {
        if (_state.value is AuthState.SignedIn) {
            _state.value = AuthState.SignedOut("Your session has expired. Please sign in again.")
        }
    }

    private fun normalize(server: String): String = ApiClient.parseServerUrl(server).toString().trimEnd('/')
}
