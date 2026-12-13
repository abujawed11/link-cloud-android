package com.linkcloud.player.player.stream

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * The prefetch proxy against a local test server (PLAN.md 6.7). Instrumented
 * (run on a phone or the emulator): OkHttp's Android build needs Android.
 *
 * Small numbers keep it quick: 64 KB chunks, a 4 MB file, 1 MB read-ahead
 * (16 chunks, refill after 2), 1 s stall timeout.
 */
@RunWith(AndroidJUnit4::class)
class StreamCacheProxyTest {
    private val chunk = 64 * 1024
    private val data = Random(42).nextBytes(4 * 1024 * 1024)
    private val config = StreamCacheConfig(
        chunkSize = chunk,
        maxCacheBytes = 64L * 1024 * 1024,
        minCacheBytes = 1L * 1024 * 1024,
        maxReadAheadBytes = 1L * 1024 * 1024,
        minReadAheadBytes = 256L * 1024,
        diskFullShrinkChunks = 2,
        stallTimeoutMs = 1_000,
        probeTimeoutMs = 5_000,
    )
    private val logs = CopyOnWriteArrayList<String>()
    private val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private lateinit var origin: TestOrigin
    private lateinit var root: File
    private val proxies = ArrayList<StreamCacheProxy>()

    @Before fun setUp() {
        origin = TestOrigin(data)
        root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "proxy-test-${System.nanoTime()}")
    }

    @After fun tearDown() {
        proxies.forEach { it.close() }
        origin.close()
        Thread.sleep(200)
        root.deleteRecursively()
    }

    private fun start(cfg: StreamCacheConfig = config, renew: (suspend () -> String?)? = null): StreamCacheProxy =
        StreamCacheProxy.start(
            origin.url, renew, root, StreamCacheProxy.clientFor(OkHttpClient(), cfg), { 1L shl 30 }, cfg,
        ) { logs += it }.also { proxies += it }

    private fun read(proxy: StreamCacheProxy, from: Long, to: Long): ByteArray {
        val request = Request.Builder().url(proxy.url).header("Range", "bytes=$from-$to").build()
        client.newCall(request).execute().use { res ->
            assertEquals(206, res.code)
            return res.body.bytes()
        }
    }

    private fun slice(from: Int, to: Int) = data.copyOfRange(from, to + 1)

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private fun logged(text: String) = logs.any { text in it }

    @Test fun sequentialReadMatchesTheOrigin() {
        val proxy = start()
        assertArrayEquals(data, read(proxy, 0, data.size - 1L))
        assertFalse(logged("download error"))
        assertEquals(StreamNetworkState.Ok, proxy.networkState)
    }

    @Test fun seekFarAheadIsNotAnError() {
        val proxy = start()
        assertArrayEquals(slice(0, 65_535), read(proxy, 0, 65_535))
        val at = 3 * 1024 * 1024
        assertArrayEquals(slice(at, at + 100_000), read(proxy, at.toLong(), at + 100_000L))
        assertFalse(logged("download error"))
        assertEquals(StreamNetworkState.Ok, proxy.networkState)
    }

    @Test fun stallIsRetriedAndRecovers() {
        origin.stallAt = 1024L * 1024 + 5_000
        origin.stallMs = 3_000 // longer than the 1 s stall timeout
        val proxy = start()
        val sawStall = AtomicBoolean(false)
        val sampling = AtomicBoolean(true)
        thread(isDaemon = true) {
            while (sampling.get()) {
                if ((proxy.currentStallMs ?: 0) > 0) sawStall.set(true)
                Thread.sleep(20)
            }
        }
        assertArrayEquals(data, read(proxy, 0, data.size - 1L))
        sampling.set(false)
        assertTrue("download error logged", logged("download error (attempt 1)"))
        assertTrue("reader saw the stall", sawStall.get())
        assertEquals(StreamNetworkState.Ok, proxy.networkState)
    }

    @Test fun expiredLoginIsRenewedOnce() {
        origin.statusFor = { n -> if (n == 2) 401 else null } // the first download is refused
        val renewals = AtomicInteger()
        val proxy = start(renew = { renewals.incrementAndGet(); origin.url + "&renewed=1" })
        assertArrayEquals(data, read(proxy, 0, data.size - 1L))
        assertEquals(1, renewals.get())
        assertTrue(logged("signed in again"))
        assertFalse(proxy.isFailed)
    }

    @Test fun refusedTwiceGivesUp() {
        origin.statusFor = { n -> if (n >= 2) 403 else null }
        val renewals = AtomicInteger()
        val proxy = start(renew = { renewals.incrementAndGet(); origin.url })
        assertTrue(waitUntil { proxy.isFailed })
        assertEquals(1, renewals.get())
        assertTrue(logged("giving up"))
        // VLC's read then fails instead of hanging.
        assertTrue(runCatching { read(proxy, 0, 1000) }.isFailure)
    }

    @Test fun fileChangedOnTheServerFails() {
        origin.etagFor = { n -> if (n == 1) "\"v1\"" else "\"v2\"" }
        val proxy = start()
        assertTrue(waitUntil { proxy.isFailed })
        assertTrue(logged("changed on the server"))
    }

    @Test fun fullDiskShrinksTheCacheAndCarriesOn() {
        val writes = AtomicInteger()
        val cfg = config.copy(writeChunk = { file, bytes, length ->
            if (writes.incrementAndGet() == 20) throw IOException("write failed: ENOSPC (No space left on device)")
            file.outputStream().use { it.write(bytes, 0, length) }
        })
        val proxy = start(cfg)
        assertArrayEquals(data, read(proxy, 0, data.size - 1L))
        assertTrue(logged("disk full: cache shrunk"))
        assertFalse(proxy.isFailed)
    }

    @Test fun fullDiskWithNoRoomGivesUp() {
        val cfg = config.copy(writeChunk = { _, _, _ -> throw IOException("write failed: ENOSPC (No space left on device)") })
        val proxy = start(cfg)
        assertTrue(waitUntil { proxy.isFailed })
        assertTrue(logged("disk full"))
        assertTrue(logged("giving up"))
    }

    @Test fun chunkDeletedUnderneathIsFetchedAgain() {
        val proxy = start()
        val end = 8 * chunk - 1
        assertArrayEquals(slice(0, end), read(proxy, 0, end.toLong()))
        proxy.dir.listFiles { f -> f.name.endsWith(".bin") }!!.forEach { it.delete() }
        assertArrayEquals(slice(0, end), read(proxy, 0, end.toLong()))
        assertTrue(logged("missing from disk"))
    }

    @Test fun windowIsRefilledOnlyAfterTheLowWaterGap() {
        val proxy = start()
        read(proxy, 0, 1_000)
        // The window (16 chunks ahead) fills up: chunks 0-16.
        val filledTo = 17.0 * chunk / data.size
        assertTrue(waitUntil { proxy.cachedRanges().firstOrNull()?.let { it.start == 0.0 && it.end >= filledTo - 1e-9 } == true })
        Thread.sleep(300)
        val before = origin.requests.size

        // VLC moves on by one chunk: still within the refill gap (2 chunks) - no request.
        read(proxy, chunk.toLong(), chunk + 1_000L)
        Thread.sleep(500)
        assertEquals(before, origin.requests.size)

        // Three chunks on: past the gap - one refill request.
        read(proxy, 3L * chunk, 3L * chunk + 1_000)
        assertTrue(waitUntil { origin.requests.size > before })
    }
}
