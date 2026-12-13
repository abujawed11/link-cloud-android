package com.linkcloud.player.player.stream

import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

enum class StreamNetworkState { Ok, Reconnecting, Failed }

/** A downloaded byte range, as fractions (0-1) of the file. */
data class CachedRange(val start: Double, val end: Double)

/** VLC's most recent request: a counter that changes with every request, and its first byte. */
data class NewestRequest(val id: Int, val start: Long)

/** Sizes and timeouts (PLAN.md 6.4). Tests use small chunks and short timeouts. */
data class StreamCacheConfig(
    val chunkSize: Int = 2 * MB,
    /** Disk cap; also never more than a quarter of the free storage. */
    val maxCacheBytes: Long = 1024L * MB,
    /** Less free storage than this (a quarter of it, really) means no cache: stream directly. */
    val minCacheBytes: Long = 256L * MB,
    /** High-water mark: download until this far ahead of VLC. */
    val maxReadAheadBytes: Long = 256L * MB,
    /** Below this much read-ahead (after a full disk) the cache gives up. */
    val minReadAheadBytes: Long = 32L * MB,
    val diskFullShrinkChunks: Int = 8,
    /** No bytes for this long = a network error (retry with backoff). Also the HTTP client's read timeout. */
    val stallTimeoutMs: Long = 20_000,
    val probeTimeoutMs: Long = 15_000,
    /** Writes a finished chunk to disk (tests swap it to simulate a full disk). */
    val writeChunk: (File, ByteArray, Int) -> Unit = ::writeChunkFile,
) {
    companion object {
        const val MB = 1024 * 1024
    }
}

private fun writeChunkFile(file: File, data: ByteArray, length: Int) {
    FileOutputStream(file).use { it.write(data, 0, length) }
}

/**
 * A tiny local HTTP server between LibVLC and the link-cloud server (port of
 * the Windows app's Services/StreamCacheProxy.cs; read
 * link-cloud-windows/docs/stream-cache-and-playback-fixes.md before changing
 * anything here). VLC plays [url] (127.0.0.1), and this class fetches the
 * real file with Range requests, keeping what it downloaded in a disk cache:
 *
 *  - a big read-ahead (256 MB) builds a real cushion on slow or bursty networks;
 *  - seeking into what's already downloaded is served from disk at once;
 *  - network drops are retried here, below VLC, which just sees a slow stream;
 *  - the seek bar knows exactly which byte ranges are cached.
 *
 * The file is cached as fixed-size chunk files in a per-session folder,
 * capped in size (least-recently-used chunks outside the read-ahead window
 * are evicted) and deleted when playback ends.
 *
 * Threading (same invariants as Windows): one [lock]; no disk or network
 * work while holding it; waiters wait on [changed] with a timeout and
 * re-check. The live chunk buffer has one writer (the downloader), which only
 * writes past [liveFilled]; readers copy below it, under the lock. Plain
 * threads: one accepts VLC's connections, one per connection, one downloads.
 */
class StreamCacheProxy private constructor(
    originUrl: String,
    private val renewUrl: (suspend () -> String?)?,
    root: File,
    private val http: OkHttpClient,
    private val config: StreamCacheConfig,
    private val log: (String) -> Unit,
) : Closeable {
    private val chunkSize = config.chunkSize

    // Swapped for a fresh one if the login token in it expires (see renewUrl).
    @Volatile private var originUrl: String = originUrl

    // The file's validators from the first response: a later response that
    // doesn't match means the file was replaced on the server mid-playback.
    private var etag: String? = null
    private var lastModified: String? = null

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val closedFlag = AtomicBoolean(false)
    private val closed: Boolean get() = closedFlag.get()
    private val secret = UUID.randomUUID().toString().replace("-", "")
    private var server: ServerSocket? = null
    private var sessionLockFile: RandomAccessFile? = null
    private var sessionLock: FileLock? = null
    private var contentType = "application/octet-stream"
    private var chunkCount = 0

    /** This session's chunk folder. */
    val dir = File(root, UUID.randomUUID().toString().replace("-", ""))

    // Cancelling an OkHttp call can do socket work: never under the lock.
    private val cancelExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "stream-cancel").apply { isDaemon = true } }

    // ── Sizing (guarded by lock) ──
    private var cacheCapBytes = 0L
    private var maxReadAheadChunks = 0                // what the cache size allows (shrunk if the disk fills up)
    private var limitReadAheadChunks = Int.MAX_VALUE  // what the network policy allows (metered data)
    private var readAheadChunks = 0                   // high-water mark: the smaller of the two
    private var refillChunks = 1                      // low-water gap: once full, resume after VLC used this much

    // ── Downloader state (guarded by lock) ──
    private var idle = false            // read-ahead window was full; waiting for the low-water mark
    private var runCall: Call? = null   // the download run in progress, so a jump can interrupt it
    private var runChunk = -1           // the chunk that run is fetching
    private var runJumped = false       // that run was interrupted because VLC moved elsewhere

    // ── Chunk state (guarded by lock) ──
    private var chunkFiles: Array<File?> = emptyArray()  // a fully downloaded chunk's file; null = not cached
    private var lastUse = LongArray(0)                   // LRU stamps for eviction
    private var useClock = 0L
    private var cachedCount = 0
    private val fileGeneration = AtomicLong()

    // The chunk being downloaded, readable before it's complete, so a reader
    // never waits for a whole chunk after a seek.
    private var liveChunk = -1
    private val liveBuffer = ByteArray(chunkSize)
    private var liveFilled = 0

    // Where VLC is reading - the download follows this.
    private var focusOffset = 0L
    private var newestRequestId = 0
    private var newestRequestStart = 0L
    private var stallSinceNs: Long? = null   // newest reader waiting for data since
    private var fatalError: String? = null
    private val downloaded = AtomicLong()

    var length = 0L
        private set
    var url = ""
        private set

    @Volatile var networkState = StreamNetworkState.Ok
        private set
    val isFailed: Boolean get() = networkState == StreamNetworkState.Failed

    /** Total bytes received from the server (for a download-speed readout). */
    val bytesDownloaded: Long get() = downloaded.get()

    /** How long VLC's current request has been waiting for data (ms), or null if it isn't. */
    val currentStallMs: Long?
        get() = lock.withLock { stallSinceNs?.let { (System.nanoTime() - it) / 1_000_000 } }

    /**
     * After a seek, VLC opens a new request at the byte where that point of
     * the video starts: that gives the seek bar an exact time ↔ byte pair.
     */
    val newestRequest: NewestRequest
        get() = lock.withLock { NewestRequest(newestRequestId, newestRequestStart) }

    /** Cached byte ranges, as fractions (0-1) of the file. */
    fun cachedRanges(): List<CachedRange> {
        val ranges = ArrayList<CachedRange>()
        lock.withLock {
            if (length <= 0) return ranges
            var runStart = -1L
            var runEnd = -1L
            for (i in 0 until chunkCount) {
                val s = i.toLong() * chunkSize
                val e = when {
                    chunkFiles[i] != null -> s + chunkLength(i)
                    i == liveChunk && liveFilled > 0 -> s + liveFilled
                    else -> continue
                }
                if (runStart >= 0 && s == runEnd) {
                    runEnd = e
                } else {
                    if (runStart >= 0) ranges += CachedRange(runStart.toDouble() / length, runEnd.toDouble() / length)
                    runStart = s
                    runEnd = e
                }
            }
            if (runStart >= 0) ranges += CachedRange(runStart.toDouble() / length, runEnd.toDouble() / length)
        }
        return ranges
    }

    /**
     * The network policy's read-ahead (PLAN.md 6.4: smaller on metered data if
     * the user asked for that). Long.MAX_VALUE = as much as the cache allows.
     */
    fun setReadAheadLimit(bytes: Long) {
        val now = lock.withLock {
            val chunks = if (bytes >= Int.MAX_VALUE.toLong() * chunkSize) Int.MAX_VALUE else maxOf(1, (bytes / chunkSize).toInt())
            if (chunks == limitReadAheadChunks) return
            limitReadAheadChunks = chunks
            recomputeReadAheadLocked()
            pulseLocked()
            readAheadChunks
        }
        log("read-ahead set to ${now.toLong() * chunkSize / MB} MB")
    }

    // ───────────────────────── Start ─────────────────────────

    private fun init(freeBytes: (File) -> Long) {
        // Size, type and Range support, from a one-byte request.
        val probe = http.newBuilder().callTimeout(config.probeTimeoutMs, TimeUnit.MILLISECONDS).build()
        probe.newCall(Request.Builder().url(originUrl).header("Range", "bytes=0-0").build()).execute().use { res ->
            if (res.code != 206) throw IOException("Server didn't answer a Range request with 206 (got ${res.code}).")
            length = LocalHttp.totalFromContentRange(res.header("Content-Range"))
                ?: throw IOException("Server didn't report the file size.")
            res.header("Content-Type")?.let { contentType = it }
            etag = res.header("ETag")
            lastModified = res.header("Last-Modified")
        }
        if (length <= 0) throw IOException("Empty file.")

        dir.mkdirs()
        // Marks this folder as in use, so cleanupStale leaves it alone. The
        // OS drops the lock if the app is killed.
        val raf = RandomAccessFile(File(dir, LOCK_FILE_NAME), "rw")
        sessionLockFile = raf
        sessionLock = raf.channel.tryLock()

        // Cache size: up to the cap, but never more than a quarter of the free storage.
        cacheCapBytes = minOf(config.maxCacheBytes, freeBytes(dir) / 4)
        if (cacheCapBytes < config.minCacheBytes) throw IOException("Not enough free storage for the stream cache.")
        maxReadAheadChunks = (minOf(config.maxReadAheadBytes, cacheCapBytes / 2) / chunkSize).toInt()
        recomputeReadAheadLocked()

        chunkCount = ((length + chunkSize - 1) / chunkSize).toInt()
        chunkFiles = arrayOfNulls(chunkCount)
        lastUse = LongArray(chunkCount)

        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = socket
        url = "http://127.0.0.1:${socket.localPort}/$secret"

        thread(isDaemon = true, name = "stream-accept") { acceptLoop(socket) }
        thread(isDaemon = true, name = "stream-fetch") { fetchLoop() }
    }

    // ───────────────────────── Local HTTP server (VLC side) ─────────────────────────

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break // closed
            }
            thread(isDaemon = true, name = "stream-client") { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                val head = LocalHttp.readHead(input) ?: return

                if (head.path != "/$secret") {
                    LocalHttp.writeHead(output, "404 Not Found", listOf("Content-Length: 0"))
                    return
                }
                if (head.method != "GET" && head.method != "HEAD") {
                    LocalHttp.writeHead(output, "405 Method Not Allowed", listOf("Content-Length: 0"))
                    return
                }

                var range = 0L..(length - 1)
                val partial = head.range != null
                if (head.range != null) {
                    range = LocalHttp.parseRange(head.range, length) ?: run {
                        LocalHttp.writeHead(
                            output,
                            "416 Range Not Satisfiable",
                            listOf("Content-Range: bytes */$length", "Content-Length: 0"),
                        )
                        return
                    }
                }

                val headers = mutableListOf(
                    "Content-Type: $contentType",
                    "Accept-Ranges: bytes",
                    "Content-Length: ${range.last - range.first + 1}",
                )
                if (partial) headers += "Content-Range: bytes ${range.first}-${range.last}/$length"
                LocalHttp.writeHead(output, if (partial) "206 Partial Content" else "200 OK", headers)
                if (head.method == "HEAD") return

                val id = lock.withLock {
                    newestRequestId++
                    newestRequestStart = range.first
                    stallSinceNs = null // a new request supersedes whatever was waiting
                    newestRequestId
                }
                serveRange(socket, input, output, range.first, range.last, id)
            } catch (e: IOException) {
                // VLC closed the connection (seek / stop), or we're shutting down.
            } catch (e: Exception) {
                log("proxy client error: $e")
            }
        }
    }

    private fun serveRange(socket: Socket, input: InputStream, output: OutputStream, start: Long, end: Long, id: Int) {
        val buffer = ByteArray(256 * 1024)
        ChunkFileReader().use { reader ->
            var pos = start
            while (pos <= end) {
                val want = minOf(buffer.size.toLong(), end - pos + 1).toInt()
                val n = read(socket, input, reader, pos, buffer, want, id)
                if (n <= 0) return // client went away while waiting
                output.write(buffer, 0, n)
                pos += n
            }
            output.flush()
        }
    }

    // Copies up to `wanted` bytes at `pos` into `buffer`, waiting for the
    // download to get there if needed. Returns 0 if the client disconnected.
    private fun read(
        socket: Socket,
        input: InputStream,
        reader: ChunkFileReader,
        pos: Long,
        buffer: ByteArray,
        wanted: Int,
        id: Int,
    ): Int {
        val chunk = (pos / chunkSize).toInt()
        val offset = (pos - chunk.toLong() * chunkSize).toInt()
        val count = minOf(wanted, chunkLength(chunk) - offset)
        var waiting = false

        try {
            while (true) {
                var file: File? = null
                var timedOut = false
                lock.withLock {
                    fatalError?.let { throw IOException(it) }
                    if (closed) throw IOException("closed")
                    val newest = id == newestRequestId
                    if (newest) setFocusLocked(pos)

                    val cached = chunkFiles[chunk]
                    when {
                        cached != null -> {
                            lastUse[chunk] = ++useClock
                            file = cached
                        }
                        liveChunk == chunk && liveFilled > offset -> {
                            val n = minOf(count, liveFilled - offset)
                            System.arraycopy(liveBuffer, offset, buffer, 0, n)
                            if (newest) stallSinceNs = null
                            return n
                        }
                        else -> {
                            if (!waiting) {
                                waiting = true
                                setFocusLocked(pos) // even an older request gets the download pointed at it
                            }
                            if (newest && stallSinceNs == null) stallSinceNs = System.nanoTime()
                            timedOut = !changed.await(1, TimeUnit.SECONDS)
                        }
                    }
                }

                val f = file
                if (f != null) {
                    val n = reader.read(f, offset, buffer, count)
                    if (n > 0) {
                        lock.withLock { if (id == newestRequestId) stallSinceNs = null }
                        return n
                    }
                    // Couldn't read it. Either it was evicted meanwhile (the
                    // entry is already gone), or it vanished from disk
                    // underneath us (Android clearing the cache folder under
                    // low storage). Then forget it so it's downloaded again;
                    // looping on the stale entry would spin a core forever.
                    var vanished = false
                    lock.withLock {
                        if (chunkFiles[chunk] == f) {
                            chunkFiles[chunk] = null
                            cachedCount--
                            vanished = true
                            pulseLocked()
                        }
                    }
                    if (vanished) log("cache chunk $chunk missing from disk, fetching it again")
                    continue
                }
                if (timedOut && !isConnected(socket, input)) return 0
            }
        } finally {
            if (waiting) lock.withLock { if (id == newestRequestId) stallSinceNs = null }
        }
    }

    // Reads chunk files for one VLC request, keeping the current chunk's file
    // open between reads (a chunk is read in 8 pieces of 256 KB). Safe because
    // chunk file names are never reused (each has a generation number), and on
    // Android a file can be deleted while open (eviction) and still be read.
    private class ChunkFileReader : Closeable {
        private var path: File? = null
        private var file: RandomAccessFile? = null

        /** 0 if the file can't be read (evicted, or gone from disk). */
        fun read(f: File, offset: Int, buffer: ByteArray, count: Int): Int = try {
            if (file == null || path != f) {
                close()
                file = RandomAccessFile(f, "r")
                path = f
            }
            val raf = file!!
            raf.seek(offset.toLong())
            var total = 0
            while (total < count) {
                val n = raf.read(buffer, total, count - total)
                if (n < 0) break
                total += n
            }
            total
        } catch (e: IOException) {
            close()
            0
        }

        override fun close() {
            try {
                file?.close()
            } catch (_: IOException) {
            }
            file = null
            path = null
        }
    }

    // VLC never sends anything after its request, so a read that returns -1
    // means it closed the connection; a read that times out means it's still there.
    private fun isConnected(socket: Socket, input: InputStream): Boolean = try {
        socket.soTimeout = 1
        input.read() != -1
    } catch (e: SocketTimeoutException) {
        true
    } catch (e: IOException) {
        false
    } finally {
        try {
            socket.soTimeout = 0
        } catch (_: IOException) {
        }
    }

    // Caller holds the lock.
    private fun setFocusLocked(pos: Long) {
        val moved = pos / chunkSize != focusOffset / chunkSize
        focusOffset = pos
        if (!moved) return
        pulseLocked()

        // If the download in progress isn't for the chunk now needed next,
        // interrupt it straight away. Otherwise it would only notice on its
        // next packet - up to the stall timeout on a stalled connection.
        val call = runCall
        if (call != null && runChunk >= 0 && nextMissingChunkLocked() != runChunk) {
            runJumped = true
            runCall = null
            cancelExecutor.execute { call.cancel() }
        }
    }

    // ───────────────────────── Downloader (server side) ─────────────────────────

    private fun fetchLoop() {
        var failures = 0
        var renewedLogin = false // a fresh URL was already tried for the current rejection
        while (!closed) {
            var next = -1
            var last = -1
            lock.withLock {
                next = nextMissingChunkLocked()
                // Hysteresis: once the read-ahead window has been filled, don't
                // top it up chunk by chunk (a request per 2 MB of playback) -
                // wait until VLC has used up refillChunks, then fetch that whole
                // stretch in one request. A gap close to VLC's position (a seek,
                // a lost chunk) still starts at once.
                if (next >= 0 && idle && next - focusChunkLocked() > readAheadChunks - refillChunks) next = -1
                idle = next < 0
                if (next >= 0) {
                    last = runEndLocked(next)
                } else if (!closed) {
                    // Read-ahead window is full; wait until VLC moves on.
                    changed.await(2, TimeUnit.SECONDS)
                }
            }
            if (next < 0) continue

            val gotData = BooleanArray(1)
            try {
                downloadRun(next, last, gotData)
                // Treat the window as full again after every run: the window
                // end moves on while a refill downloads, and topping up those
                // last chunks straight away meant a tiny extra request after
                // each refill. Gaps near VLC's position still start at once.
                lock.withLock { idle = true }
                failures = 0
                if (gotData[0]) renewedLogin = false
                setNetworkState(StreamNetworkState.Ok)
            } catch (e: AuthRejectedException) {
                if (closed) break
                // The login token in the URL has most likely expired (e.g.
                // after a long pause). Get a fresh URL once; if the server
                // still refuses, it's a real refusal.
                val fresh = if (renewedLogin) null else tryRenewUrl()
                if (fresh == null) {
                    giveUp(e.message.orEmpty())
                    break
                }
                renewedLogin = true
                originUrl = fresh
                log("${e.message} - signed in again, retrying with a fresh stream URL")
            } catch (e: FatalStreamException) {
                if (!closed) giveUp(e.message.orEmpty())
                break
            } catch (e: Exception) {
                if (closed) break
                failures = if (gotData[0]) 1 else failures + 1
                setNetworkState(StreamNetworkState.Reconnecting)
                log("download error (attempt $failures): ${e.javaClass.simpleName}: ${e.message}")
                sleepUnlessClosed(minOf(10_000L, 1_000L shl (failures - 1).coerceAtMost(4)))
            }
        }
    }

    private fun sleepUnlessClosed(ms: Long) {
        val until = System.nanoTime() + ms * 1_000_000
        lock.withLock {
            while (!closed) {
                val left = until - System.nanoTime()
                if (left <= 0) break
                changed.awaitNanos(left)
            }
        }
    }

    private fun giveUp(message: String) {
        log("giving up: $message")
        lock.withLock {
            fatalError = message
            pulseLocked()
        }
        setNetworkState(StreamNetworkState.Failed)
    }

    private fun tryRenewUrl(): String? {
        val renew = renewUrl ?: return null
        return try {
            runBlocking { renew() } // this is the downloader's own thread
        } catch (e: Exception) {
            log("couldn't renew the stream URL: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    // One Range request for chunks first..last (a run of missing chunks),
    // downloaded in order until done or until VLC's position jumps somewhere
    // this run isn't useful for (setFocusLocked then cancels it).
    private fun downloadRun(first: Int, last: Int, gotData: BooleanArray) {
        val stats = RunStats()
        val startedNs = System.nanoTime()
        val bytesAtStart = bytesDownloaded
        val from = first.toLong() * chunkSize
        val to = minOf(length, (last + 1).toLong() * chunkSize) - 1
        // A bounded range: when the run completes, the response has been read
        // to its end, so the connection is reused for the next run. OkHttp
        // uses HTTP/2 when the server offers it: abandoning a run then resets
        // one stream rather than dropping the connection.
        val call = http.newCall(Request.Builder().url(originUrl).header("Range", "bytes=$from-$to").build())
        var aheadChunks = 0
        lock.withLock {
            runCall = call
            runChunk = first
            runJumped = false
            aheadChunks = cachedAheadChunksLocked()
        }
        if (closed) call.cancel() // closed just before runCall was set
        try {
            downloadRunCore(first, last, call, gotData, stats)
        } catch (e: IOException) {
            if (closed || !runJumped()) throw e
            // Interrupted by a jump: not an error. The fetch loop starts over
            // from VLC's new position right away.
            lock.withLock { liveChunk = -1 }
            stats.end = "interrupted (VLC jumped elsewhere)"
        } finally {
            lock.withLock {
                if (runCall === call) runCall = null
                runChunk = -1
            }
            logRun(
                first, last, aheadChunks, stats, bytesDownloaded - bytesAtStart, System.nanoTime() - startedNs,
                stats.end ?: if (closed) "cancelled (player closed)" else "failed (see next line)",
            )
        }
    }

    private class RunStats {
        var chunksDone = 0
        var end: String? = null // why the run ended; null = it threw
    }

    private fun runJumped(): Boolean = lock.withLock { runJumped }

    private fun downloadRunCore(first: Int, last: Int, call: Call, gotData: BooleanArray, stats: RunStats) {
        val response = try {
            call.execute()
        } catch (e: SocketTimeoutException) {
            if (runJumped()) throw e
            throw IOException("Server didn't respond within ${config.stallTimeoutMs / 1000}s.")
        }
        response.use { res ->
            when (res.code) {
                401, 403 -> throw AuthRejectedException("Server refused the stream (${res.code})")
                404, 410 -> throw FatalStreamException("Server refused the stream (${res.code}).")
                206 -> Unit
                else -> throw IOException("Unexpected status ${res.code}.")
            }
            val from = LocalHttp.startFromContentRange(res.header("Content-Range"))
            if (from != null && from != first.toLong() * chunkSize) {
                throw IOException("Server returned range starting at $from, asked for ${first.toLong() * chunkSize}.")
            }
            ensureSameFile(res)

            val body = res.body.byteStream()
            var chunk = first
            while (true) {
                val size = chunkLength(chunk)
                lock.withLock {
                    liveChunk = chunk
                    liveFilled = 0
                }

                var filled = 0
                while (filled < size) {
                    val n = try {
                        body.read(liveBuffer, filled, size - filled)
                    } catch (e: SocketTimeoutException) {
                        if (runJumped()) throw e
                        throw IOException("No data from the server for ${config.stallTimeoutMs / 1000}s.")
                    }
                    if (n < 0) throw IOException("Server closed the connection early.")

                    filled += n
                    if (!gotData[0]) {
                        gotData[0] = true
                        // Data is flowing again: clear "reconnecting" now, not
                        // when this (possibly minutes-long) run finishes.
                        setNetworkState(StreamNetworkState.Ok)
                    }
                    downloaded.addAndGet(n.toLong())
                    val abandon = lock.withLock {
                        liveFilled = filled
                        val jumped = nextMissingChunkLocked() != chunk // VLC moved elsewhere
                        if (jumped) liveChunk = -1
                        pulseLocked()
                        jumped
                    }
                    if (abandon) {
                        stats.end = "abandoned mid-chunk (VLC moved elsewhere)"
                        return
                    }
                }

                // All of this chunk is in memory (readable as the live chunk),
                // so the run is now effectively on the next one. Without this,
                // VLC reading on into the next chunk while this one is still
                // being written looked like a jump, which interrupted the run -
                // a new request per 2 MB while playback caught up (§3.6).
                if (chunk < last) lock.withLock { runChunk = chunk + 1 }

                dir.mkdirs() // in case Android cleared the cache folder
                val file = File(dir, "${chunk}_${fileGeneration.incrementAndGet()}.bin")
                try {
                    config.writeChunk(file, liveBuffer, size)
                } catch (e: IOException) {
                    if (!isDiskFull(e)) throw e
                    file.delete()
                    shrinkForFullDisk() // throws FatalStreamException if too little room is left
                    stats.end = "disk full, cache shrunk"
                    return // the fetch loop retries with the smaller cache
                }

                val evicted = ArrayList<File>()
                val keepGoing = lock.withLock {
                    chunkFiles[chunk] = file
                    cachedCount++
                    lastUse[chunk] = ++useClock
                    liveChunk = -1
                    evictLocked(evicted)
                    val more = chunk < last && nextMissingChunkLocked() == chunk + 1
                    if (more) runChunk = chunk + 1
                    pulseLocked()
                    more
                }
                stats.chunksDone++
                evicted.forEach { it.delete() }
                if (!keepGoing) {
                    stats.end = if (chunk == last) "complete" else "stopped early (VLC moved elsewhere)"
                    return
                }
                chunk++
            }
        }
    }

    // Bytes from a replaced file mixed into the cache would play as garbage,
    // so stop if the file no longer matches what the first response described.
    // (The player then reopens it, streaming directly.)
    private fun ensureSameFile(res: Response) {
        val changedFile =
            (etag != null && res.header("ETag")?.let { it != etag } == true) ||
                (lastModified != null && res.header("Last-Modified")?.let { it != lastModified } == true) ||
                (LocalHttp.totalFromContentRange(res.header("Content-Range"))?.let { it != length } == true)
        if (changedFile) throw FatalStreamException("The file was changed on the server during playback.")
    }

    // One line per download run, so the read-ahead behaviour can be checked
    // from stream.log (healthy: one ~32 MB refill every few minutes once full).
    private fun logRun(first: Int, last: Int, aheadChunks: Int, stats: RunStats, bytes: Long, elapsedNs: Long, end: String) {
        val seconds = maxOf(elapsedNs / 1e9, 0.001)
        log(
            "download chunks $first-$last (${formatBytes((last - first + 1).toLong() * chunkSize)} asked, " +
                "at ${formatBytes(first.toLong() * chunkSize)} of ${formatBytes(length)}, " +
                "${formatBytes(aheadChunks.toLong() * chunkSize)} already buffered ahead): " +
                "saved ${stats.chunksDone} chunks, received ${formatBytes(bytes)} in ${String.format(Locale.US, "%.1f", seconds)}s " +
                "(${formatBytes((bytes / seconds).toLong())}/s) - $end",
        )
    }

    // ───────────────────────── Chunk bookkeeping (caller holds the lock) ─────────────────────────

    private fun focusChunkLocked(): Int = (focusOffset / chunkSize).toInt()

    // Chunks cached contiguously from VLC's position onwards.
    private fun cachedAheadChunksLocked(): Int {
        var count = 0
        var i = focusChunkLocked()
        while (i < chunkCount && chunkFiles[i] != null) {
            count++
            i++
        }
        return count
    }

    // First chunk not yet cached from VLC's position to the end of the read-ahead window, or -1.
    private fun nextMissingChunkLocked(): Int {
        val focus = focusChunkLocked()
        val last = minOf(chunkCount - 1, focus + readAheadChunks)
        for (i in focus..last) if (chunkFiles[i] == null) return i
        return -1
    }

    // Last chunk of the run of missing chunks starting at `first`, within the
    // read-ahead window (so one request covers exactly what's needed).
    private fun runEndLocked(first: Int): Int {
        val windowEnd = minOf(chunkCount - 1, focusChunkLocked() + readAheadChunks)
        var end = first
        while (end < windowEnd && chunkFiles[end + 1] == null) end++
        return end
    }

    private fun recomputeReadAheadLocked() {
        readAheadChunks = minOf(maxReadAheadChunks, limitReadAheadChunks).coerceAtLeast(0)
        refillChunks = maxOf(1, readAheadChunks / 8)
    }

    // Drops least-recently-used chunks outside the protected window around
    // VLC's position until the cache is back under its cap. Only collects the
    // files: the caller deletes them after releasing the lock.
    private fun evictLocked(toDelete: MutableList<File>) {
        val focus = focusChunkLocked()
        val protectFrom = focus - 2
        val protectTo = focus + readAheadChunks
        while (cachedCount.toLong() * chunkSize > cacheCapBytes) {
            var victim = -1
            var oldest = Long.MAX_VALUE
            for (i in 0 until chunkCount) {
                if (chunkFiles[i] == null || i in protectFrom..protectTo) continue
                if (lastUse[i] < oldest) {
                    oldest = lastUse[i]
                    victim = i
                }
            }
            if (victim < 0) return
            toDelete += chunkFiles[victim]!!
            chunkFiles[victim] = null
            cachedCount--
        }
    }

    // The disk filled up (something else used the space since the cache cap
    // was worked out). Shrink the cache below what it holds now and evict, so
    // the next write has room; give up - and let the player stream directly -
    // once the read-ahead would be too small to be worth it. Each call shrinks
    // the read-ahead, so this always ends.
    private fun shrinkForFullDisk() {
        val evicted = ArrayList<File>()
        var cap = 0L
        var readAhead = 0
        lock.withLock {
            cacheCapBytes = maxOf(0L, (cachedCount - config.diskFullShrinkChunks).toLong() * chunkSize)
            maxReadAheadChunks = maxOf(
                0,
                minOf(readAheadChunks - config.diskFullShrinkChunks, (cacheCapBytes / 2 / chunkSize).toInt()),
            )
            recomputeReadAheadLocked()
            cap = cacheCapBytes
            readAhead = maxReadAheadChunks
            evictLocked(evicted)
        }
        evicted.forEach { it.delete() }
        log("disk full: cache shrunk to ${cap / MB} MB, read-ahead ${readAhead.toLong() * chunkSize / MB} MB")
        if (readAhead.toLong() * chunkSize < config.minReadAheadBytes) {
            throw FatalStreamException("Not enough free storage left for the stream cache.")
        }
    }

    private fun chunkLength(chunk: Int): Int = minOf(chunkSize.toLong(), length - chunk.toLong() * chunkSize).toInt()

    private fun setNetworkState(state: StreamNetworkState) {
        if (networkState == StreamNetworkState.Failed) return
        networkState = state
    }

    private fun pulseLocked() = changed.signalAll()

    // ───────────────────────── Cleanup ─────────────────────────

    /**
     * Stops everything. Returns at once: cancelling the download and deleting
     * up to ~500 chunk files happens on a background thread (never on the
     * main thread, which calls this when the player closes).
     */
    override fun close() {
        if (!closedFlag.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "stream-close") {
            val call = lock.withLock {
                pulseLocked()
                runCall
            }
            call?.cancel()
            try {
                server?.close()
            } catch (_: IOException) {
            }
            try {
                sessionLock?.release()
                sessionLockFile?.close()
            } catch (_: IOException) {
            }
            cancelExecutor.shutdown()
            // Retried while in-flight reads and writes notice the close.
            // Anything still left (app killed first) goes in cleanupStale.
            repeat(10) {
                if (!dir.exists() || dir.deleteRecursively()) return@thread
                Thread.sleep(500)
            }
        }
    }

    private class FatalStreamException(message: String) : Exception(message)

    // 401/403: probably an expired login token - worth one retry with a fresh URL.
    private class AuthRejectedException(message: String) : Exception(message)

    companion object {
        private const val MB = StreamCacheConfig.MB
        private const val LOCK_FILE_NAME = ".session.lock"
        private const val STALE_MIN_AGE_MS = 2 * 60_000L

        /**
         * Probes the server (size, type, Range support) and starts the local
         * server. Blocking (network): call it off the main thread. Throws if
         * the file can't be proxied - the caller should then stream directly.
         *
         * @param renewUrl a fresh stream URL (signing in again if needed) when
         *   the server rejects the current one's login token; null if it can't.
         * @param http a client from [clientFor].
         */
        fun start(
            originUrl: String,
            renewUrl: (suspend () -> String?)?,
            root: File,
            http: OkHttpClient,
            freeBytes: (File) -> Long,
            config: StreamCacheConfig = StreamCacheConfig(),
            log: (String) -> Unit,
        ): StreamCacheProxy {
            val proxy = StreamCacheProxy(originUrl, renewUrl, root, http, config, log)
            try {
                proxy.init(freeBytes)
                return proxy
            } catch (e: Throwable) {
                proxy.close()
                throw e
            }
        }

        /** The HTTP client the proxy needs: no cookies (the token is in the URL), stall timeout as read timeout. */
        fun clientFor(base: OkHttpClient, config: StreamCacheConfig = StreamCacheConfig()): OkHttpClient =
            base.newBuilder()
                .cookieJar(okhttp3.CookieJar.NO_COOKIES)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(config.stallTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(config.stallTimeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS) // streaming; stalls are caught per read instead
                .build()

        /**
         * Removes cache folders left by a session that was killed. A live
         * session holds its lock file locked; folders without one are only
         * removed once they're a couple of minutes old (one may be starting).
         */
        fun cleanupStale(root: File) {
            root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                if (!isLiveSession(dir)) dir.deleteRecursively()
            }
        }

        private fun isLiveSession(dir: File): Boolean {
            val lockFile = File(dir, LOCK_FILE_NAME)
            if (!lockFile.exists()) return System.currentTimeMillis() - dir.lastModified() < STALE_MIN_AGE_MS
            return try {
                RandomAccessFile(lockFile, "rw").use { raf ->
                    val held = raf.channel.tryLock() ?: return true // locked by another process
                    held.release()
                    false
                }
            } catch (e: OverlappingFileLockException) {
                true // locked by this process: a session that's running now
            } catch (e: IOException) {
                true
            }
        }

        // ENOSPC on Android ("No space left on device" on a desktop JVM).
        private fun isDiskFull(e: IOException): Boolean =
            generateSequence(e as Throwable) { it.cause }.any { t ->
                t.message?.let { "ENOSPC" in it || "No space left" in it } == true
            }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1L shl 30).toDouble())
            bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1L shl 20).toDouble())
            else -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        }
    }
}
