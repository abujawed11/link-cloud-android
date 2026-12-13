package com.linkcloud.player.core.net

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the server's login cookie (`token`, a JWT) like the Windows app's
 * CookieContainer, and lets the app read it directly: LibVLC can't share
 * OkHttp's cookies, so the stream URL carries the token as `?token=`.
 *
 * In memory only for now; Phase 1 persists the session.
 */
@Singleton
class SessionCookieJar @Inject constructor() : CookieJar {
    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (cookie in cookies) {
            this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            if (cookie.expiresAt > System.currentTimeMillis()) this.cookies += cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.filter { it.matches(url) }
    }

    @Synchronized
    fun value(url: HttpUrl, name: String): String? = loadForRequest(url).firstOrNull { it.name == name }?.value

    @Synchronized
    fun clear() = cookies.clear()
}
