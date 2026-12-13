package com.linkcloud.player.core.net

import android.content.Context
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.core.security.SecureFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the server's login cookie (`token`, a JWT) like the Windows app's
 * CookieContainer, and lets the app read it directly: LibVLC can't share
 * OkHttp's cookies, so the stream URL carries the token as `?token=`.
 *
 * When [persist] is on ("Remember me"), the cookies are also saved to an
 * encrypted file, so the app is still signed in after a restart without
 * logging in again. Saving happens on a background thread.
 */
@Singleton
class SessionCookieJar @Inject constructor(
    @ApplicationContext context: Context,
    private val json: Json,
) : CookieJar {
    private val store = SecureFile(File(context.filesDir, "secure/cookies.bin"))
    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "CookieSaver").apply { isDaemon = true } }
    private val cookies = mutableListOf<Cookie>()
    private var loaded = false

    /** Save cookies to disk. Off = in memory only (this run of the app). */
    @Volatile
    var persist: Boolean = false
        set(value) {
            field = value
            if (value) scheduleSave() else saver.execute { store.delete() }
        }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        ensureLoaded()
        var changed = false
        for (cookie in cookies) {
            changed = this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path } || changed
            if (cookie.expiresAt > System.currentTimeMillis()) {
                this.cookies += cookie
                changed = true
            }
        }
        if (changed) scheduleSave()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        ensureLoaded()
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.filter { it.matches(url) }
    }

    @Synchronized
    fun value(url: HttpUrl, name: String): String? = loadForRequest(url).firstOrNull { it.name == name }?.value

    @Synchronized
    fun clear() {
        loaded = true
        cookies.clear()
        saver.execute { store.delete() }
    }

    // Read the saved cookies the first time they are needed (on OkHttp's
    // thread, never the main one).
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val bytes = store.read() ?: return
        try {
            val saved = json.decodeFromString(ListSerializer(SavedCookie.serializer()), bytes.decodeToString())
            val now = System.currentTimeMillis()
            cookies += saved.mapNotNull { it.toCookie() }.filter { it.expiresAt > now }
        } catch (e: Exception) {
            AppLog.write("app.log", "saved cookies unreadable, ignored: ${e.javaClass.simpleName}")
        }
    }

    private fun scheduleSave() {
        if (!persist) return
        // Session cookies (no expiry) are kept too: "Remember me" means the
        // app's session outlives the process. An expired JWT is answered with
        // 401, and AuthRepository then signs in again with the saved login.
        val snapshot = synchronized(this) { cookies.map(SavedCookie::from) }
        saver.execute {
            try {
                store.write(json.encodeToString(ListSerializer(SavedCookie.serializer()), snapshot).encodeToByteArray())
            } catch (e: Exception) {
                AppLog.write("app.log", "saving cookies failed: $e")
            }
        }
    }

    @Serializable
    private data class SavedCookie(
        val name: String,
        val value: String,
        val expiresAt: Long,
        val domain: String,
        val path: String,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
    ) {
        fun toCookie(): Cookie? = runCatching {
            Cookie.Builder().name(name).value(value).expiresAt(expiresAt).path(path)
                .apply {
                    if (hostOnly) hostOnlyDomain(domain) else domain(domain)
                    if (secure) secure()
                    if (httpOnly) httpOnly()
                }
                .build()
        }.getOrNull()

        companion object {
            fun from(c: Cookie) = SavedCookie(c.name, c.value, c.expiresAt, c.domain, c.path, c.secure, c.httpOnly, c.hostOnly)
        }
    }
}
