package com.linkcloud.player.data.library

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The server's ISO-8601 timestamps ("2026-12-13T10:20:30.123Z"). */
object Dates {
    private val versionFormat = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    /** Epoch millis, or null if missing or unreadable. A time without a zone is taken as UTC. */
    fun parse(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return runCatching { Instant.parse(text).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()
    }

    /** Epoch millis → the ISO-8601 UTC text the server takes ("2026-12-13T10:20:30.123Z"). */
    fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

    /** Thumbnail cache key, same text as the Windows app sends (`yyyyMMddTHHmmssZ`, UTC). */
    fun thumbnailVersion(generatedAt: String): String =
        parse(generatedAt)?.let { versionFormat.format(Instant.ofEpochMilli(it)) }
            ?: generatedAt.filter { it.isLetterOrDigit() }
}
