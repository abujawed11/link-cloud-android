package com.linkcloud.player.player.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import com.linkcloud.player.core.log.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread

/** How much to prefetch on mobile data (PLAN.md 6.4). The Settings screen (Phase 7) will offer it. */
enum class MobilePrefetch(val limitBytes: Long) {
    Off(32L * StreamCacheConfig.MB),
    Small(64L * StreamCacheConfig.MB),
    Full(Long.MAX_VALUE),
}

/**
 * Starts a [StreamCacheProxy] for the player (the Windows MainWindow's
 * StartProxyAsync), with the app's HTTP client and the Android numbers from
 * PLAN.md 6.4: 1 GB cache (at most a quarter of the free storage), 256 MB
 * read-ahead, in `cacheDir/stream-cache`.
 */
@Singleton
class StreamCacheFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    okHttp: OkHttpClient,
) {
    private val root = File(context.cacheDir, "stream-cache")
    private val config = StreamCacheConfig()
    private val http = StreamCacheProxy.clientFor(okHttp, config)

    /**
     * Probes the server and starts the proxy; null if it can't (no Range
     * support, server unreachable, too little storage): the player then
     * streams the server URL directly.
     */
    suspend fun start(originUrl: String, renewUrl: suspend () -> String?): StreamCacheProxy? {
        // The probe is a blocking call: if the player closes meanwhile, the
        // result is thrown away - close it then, or its threads keep running.
        var started: StreamCacheProxy? = null
        return try {
            withContext(Dispatchers.IO) {
                StreamCacheProxy.start(originUrl, renewUrl, root, http, ::freeBytes, config, ::log).also { started = it }
            }
        } catch (e: CancellationException) {
            started?.close()
            throw e
        } catch (e: Exception) {
            log("stream cache unavailable, streaming directly: ${e.message}")
            null
        }
    }

    /** Removes cache folders left by a session that was killed (at app start, in the background). */
    fun cleanupStale() {
        thread(isDaemon = true, name = "stream-cleanup") {
            try {
                StreamCacheProxy.cleanupStale(root)
            } catch (e: Exception) {
                log("stale cache cleanup failed: $e")
            }
        }
    }

    /**
     * Calls [onLimit] with the read-ahead limit for the current network now
     * and whenever it changes between metered (mobile data) and unmetered.
     * Close the result to stop watching.
     */
    fun watchNetwork(onLimit: (Long) -> Unit): AutoCloseable {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        var last: Long? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                val limit = if (metered) mobilePrefetch().limitBytes else Long.MAX_VALUE
                if (limit == last) return
                if (last != null || limit != Long.MAX_VALUE) {
                    log("network ${if (metered) "metered" else "unmetered"}: prefetch ${if (limit == Long.MAX_VALUE) "full" else "${limit / StreamCacheConfig.MB} MB"}")
                }
                last = limit
                onLimit(limit)
            }
        }
        return try {
            connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            AutoCloseable { runCatching { connectivity.unregisterNetworkCallback(callback) } }
        } catch (e: Exception) {
            log("can't watch the network: $e")
            AutoCloseable { }
        }
    }

    // Decided 2026-12-13: Full on mobile data too. Stored so Settings can change it later.
    private fun mobilePrefetch(): MobilePrefetch {
        val name = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("mobile_prefetch", null)
        return MobilePrefetch.entries.firstOrNull { it.name == name } ?: MobilePrefetch.Full
    }

    // What the app could use, counting cache files Android would clear for it.
    private fun freeBytes(dir: File): Long = try {
        val storage = context.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(dir))
    } catch (e: Exception) {
        dir.usableSpace
    }

    private fun log(message: String) = AppLog.write("stream.log", message)
}
