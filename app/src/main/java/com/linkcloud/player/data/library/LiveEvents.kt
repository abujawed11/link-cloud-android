package com.linkcloud.player.data.library

import androidx.annotation.MainThread
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.LibraryEvent
import com.linkcloud.player.data.auth.AuthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Live library updates while the app is on screen (port of the Windows
 * app's LiveEvents.cs): one long GET /api/jobs/events, read as Server-Sent
 * Events. A rename, delete or new file on another device (or the server
 * finishing a download) shows up here within a second or two.
 *
 * - Started in `onStart`, stopped in `onStop`: no connection in the background.
 * - The 60 s read timeout is the watchdog (the server pings every 25 s).
 * - Reconnects with backoff: the server's `retry:`, doubling up to 60 s,
 *   back to the start once a connection has held for a minute.
 * - 401: signs in again once with the saved login; if that fails it stops
 *   (the next normal API call takes the user to the login screen).
 * - Events sent while disconnected are lost, so each reconnect refreshes the
 *   library if it is older than the moment the stream went down.
 *
 * Watch state (progress, My List, watched) has no live event on the server;
 * Home refreshes for that when it comes back on screen.
 */
@Singleton
class LiveEvents @Inject constructor(
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val library: LibraryRepository,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var applyJob: Job? = null
    private val queued = mutableListOf<LibraryEvent>()

    @Volatile
    private var call: Call? = null

    /** When the stream last went down (epoch ms); null before the first connection or while connected. */
    private var downSince: Long? = null
    private var retryMs = DEFAULT_RETRY_MS

    @MainThread
    fun start() {
        if (job?.isActive == true || auth.account == null) return
        job = scope.launch { run() }
    }

    @MainThread
    fun stop() {
        val running = job ?: return
        job = null
        call?.cancel() // the blocking read ends at once
        running.cancel()
        if (downSince == null) downSince = System.currentTimeMillis()
        log("stopped")
    }

    private suspend fun run() {
        var backoff = 0L
        var renewedOnce = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (backoff > 0) delay(backoff)
            if (auth.account == null) return
            val started = System.currentTimeMillis()
            val reason: String = try {
                val newCall = api.newEventsCall()
                call = newCall
                withContext(Dispatchers.IO) {
                    api.openEvents(newCall).use { res ->
                        renewedOnce = false
                        read(res.body.source())
                    }
                }
                "server closed the stream"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (!e.isUnauthorized) {
                    e.message ?: "server error"
                } else {
                    markDown()
                    val renewed = !renewedOnce && runCatching { auth.renew() }.getOrDefault(false)
                    if (!renewed) {
                        log("stopped: session expired and could not be renewed")
                        return
                    }
                    renewedOnce = true
                    log("session renewed, reconnecting")
                    backoff = 0
                    continue
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // stop() cancelled the call: end quietly
                e.message ?: e.javaClass.simpleName
            } finally {
                call = null
            }
            markDown()
            // A connection that held for a while was healthy: start the backoff over.
            backoff = if (System.currentTimeMillis() - started >= STABLE_AFTER_MS || backoff == 0L) retryMs
            else (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            log("disconnected ($reason); retrying in ${backoff / 1000.0} s")
        }
    }

    // Standard SSE: "event:" / "data:" lines, a blank line ends an event,
    // ":" lines are comments, "retry:" sets the reconnect delay.
    private suspend fun read(source: okio.BufferedSource) {
        var eventName: String? = null
        val data = StringBuilder()
        while (true) {
            val line = source.readUtf8Line() ?: return // the server ended the response
            if (line.isEmpty()) {
                if (data.isNotEmpty()) {
                    val name = eventName ?: "message"
                    val text = data.toString()
                    withContext(Dispatchers.Main) { dispatch(name, text) }
                }
                eventName = null
                data.setLength(0)
                continue
            }
            if (line[0] == ':') continue
            val colon = line.indexOf(':')
            val field = if (colon < 0) line else line.substring(0, colon)
            var value = if (colon < 0) "" else line.substring(colon + 1)
            if (value.startsWith(' ')) value = value.substring(1)
            when (field) {
                "event" -> eventName = value
                "data" -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(value)
                }
                "retry" -> value.toLongOrNull()?.takeIf { it > 0 }?.let { retryMs = it }
            }
        }
    }

    @MainThread
    private fun dispatch(name: String, data: String) {
        when (name) {
            "hello" -> {
                val wentDown = downSince
                downSince = null
                log(if (wentDown != null) "reconnected" else "connected")
                // Missed events while down: catch up, unless the list is newer than that.
                if (wentDown != null && library.state.value.refreshedAt < wentDown) {
                    scope.launch { library.refresh() }
                }
            }
            "library" -> {
                val event = try {
                    json.decodeFromString(LibraryEvent.serializer(), data)
                } catch (e: Exception) {
                    log("ignored a malformed 'library' event: ${e.message}")
                    return
                }
                if (event.fileIds.isEmpty()) return
                queued += event
                // A bulk action sends several events at once: apply them together.
                if (applyJob?.isActive != true) {
                    applyJob = scope.launch {
                        delay(COALESCE_MS)
                        val batch = queued.toList()
                        queued.clear()
                        try {
                            library.applyLiveEvent(batch)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log("applying an update failed ($e); refreshing")
                            library.refresh()
                        }
                    }
                }
            }
            // progress (download jobs), storyboard, r2, media-info, ping: not used here.
        }
    }

    private suspend fun markDown() = withContext(Dispatchers.Main) {
        if (downSince == null) downSince = System.currentTimeMillis()
    }

    private fun log(message: String) = AppLog.write("live.log", message)

    private companion object {
        const val DEFAULT_RETRY_MS = 3_000L // the server's `retry:` overrides this
        const val MAX_BACKOFF_MS = 60_000L
        const val STABLE_AFTER_MS = 60_000L
        const val COALESCE_MS = 300L
    }
}
