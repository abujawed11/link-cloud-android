package com.linkcloud.player.player.stream

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A stand-in for the link-cloud server's /api/files/:id/stream: serves
 * [data] with Range support, and can misbehave on purpose (stall, refuse,
 * change the file) for the proxy tests.
 */
class TestOrigin(private val data: ByteArray) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val count = AtomicInteger()
    @Volatile private var closed = false

    val url: String get() = "http://127.0.0.1:${server.localPort}/api/files/1/stream?token=test"

    /** Range header of every request, in order (the first is the proxy's probe). */
    val requests = CopyOnWriteArrayList<String>()

    /** Status to answer instead of 206, by request number (1 = the probe); null = serve normally. */
    @Volatile var statusFor: (Int) -> Int? = { null }

    /** ETag by request number. */
    @Volatile var etagFor: (Int) -> String = { "\"v1\"" }

    /** Once: stop sending at this byte offset for [stallMs], then drop the connection. */
    @Volatile var stallAt: Long? = null
    @Volatile var stallMs = 0L

    init {
        thread(isDaemon = true, name = "test-origin") {
            while (!closed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) { handle(socket) }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use {
            try {
                val headers = readHeaders(socket.getInputStream()) ?: return
                val n = count.incrementAndGet()
                val range = headers["range"]
                requests += range ?: "none"
                val out = socket.getOutputStream()

                statusFor(n)?.let { code ->
                    out.write("HTTP/1.1 $code Refused\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                var start = 0L
                var end = data.size - 1L
                if (range != null) {
                    val spec = range.removePrefix("bytes=")
                    start = spec.substringBefore('-').toLong()
                    spec.substringAfter('-').takeIf { it.isNotEmpty() }?.let { end = minOf(it.toLong(), end) }
                }
                val head = "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: video/mp4\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "ETag: ${etagFor(n)}\r\n" +
                    "Content-Length: ${end - start + 1}\r\n" +
                    "Content-Range: bytes $start-$end/${data.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(head.toByteArray())

                var pos = start
                while (pos <= end) {
                    val piece = minOf(16 * 1024L, end - pos + 1).toInt()
                    val stall = stallAt
                    if (stall != null && stall >= pos && stall < pos + piece) {
                        out.write(data, pos.toInt(), (stall - pos).toInt())
                        out.flush()
                        stallAt = null
                        Thread.sleep(stallMs) // the network "drops"...
                        return                 // ...and the connection with it
                    }
                    out.write(data, pos.toInt(), piece)
                    pos += piece
                }
                out.flush()
            } catch (e: IOException) {
                // The proxy cancelled the request (a jump) or closed.
            }
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String>? {
        val bytes = StringBuilder()
        while (!bytes.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) return null
            bytes.append(b.toChar())
        }
        return bytes.lines().drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon > 0) line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim() else null
        }.toMap()
    }

    override fun close() {
        closed = true
        server.close()
    }
}
