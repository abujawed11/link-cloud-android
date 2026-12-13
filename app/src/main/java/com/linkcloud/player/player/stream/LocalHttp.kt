package com.linkcloud.player.player.stream

import java.io.InputStream
import java.io.OutputStream

/** The parts of an HTTP request the proxy cares about. */
internal data class RequestHead(val method: String, val path: String, val range: String?)

/**
 * The few bits of HTTP/1.1 the local proxy speaks to VLC (port of the
 * Windows StreamCacheProxy's ReadRequestHeadAsync / TryParseRange /
 * WriteHeadAsync). Pure functions, unit-tested.
 */
internal object LocalHttp {
    private const val MAX_HEAD_BYTES = 16 * 1024

    /** Reads up to the blank line after the headers; null if the client went away or sent junk. */
    fun readHead(input: InputStream): RequestHead? {
        val buffer = ByteArray(MAX_HEAD_BYTES)
        var filled = 0
        while (true) {
            if (filled == buffer.size) return null // headers too large
            val n = input.read(buffer, filled, buffer.size - filled)
            if (n <= 0) return null
            filled += n
            val text = String(buffer, 0, filled, Charsets.ISO_8859_1)
            val end = text.indexOf("\r\n\r\n")
            if (end < 0) continue
            return parseHead(text.substring(0, end))
        }
    }

    fun parseHead(head: String): RequestHead? {
        val lines = head.split("\r\n")
        val requestLine = lines.first().split(' ')
        if (requestLine.size < 2) return null
        var range: String? = null
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("Range", ignoreCase = true)) {
                range = line.substring(colon + 1).trim()
            }
        }
        val path = requestLine[1].substringBefore('?')
        return RequestHead(requestLine[0].uppercase(), path, range)
    }

    /**
     * "bytes=a-b", "bytes=a-" or "bytes=-n" (first range only; VLC never asks
     * for more). Returns the inclusive byte range, or null if it can't be
     * satisfied (answer 416).
     */
    fun parseRange(header: String, length: Long): LongRange? {
        if (!header.startsWith("bytes=", ignoreCase = true)) return null
        val spec = header.substring(6).substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()

        if (a.isEmpty()) {
            val suffix = b.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            return maxOf(0, length - suffix)..(length - 1)
        }
        val start = a.toLongOrNull() ?: return null
        if (start < 0 || start >= length) return null
        var end = length - 1
        if (b.isNotEmpty()) {
            val asked = b.toLongOrNull() ?: return null
            if (asked < start) return null
            end = minOf(asked, length - 1) // past-the-end is clamped, per RFC 9110
        }
        return start..end
    }

    /** "bytes 0-0/12345" → 12345 (the total), from a Content-Range header. */
    fun totalFromContentRange(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()

    /** "bytes 100-199/12345" → 100. */
    fun startFromContentRange(header: String?): Long? =
        header?.removePrefix("bytes")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()

    fun writeHead(output: OutputStream, status: String, headers: List<String>) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        headers.forEach { sb.append(it).append("\r\n") }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }
}
