package com.linkcloud.player.data.download

import com.linkcloud.player.data.api.FileItem
import java.util.Locale

enum class DownloadStatus {
    /** Waiting for its turn, or for the network. */
    Queued,
    Downloading,
    /** By the user. */
    Paused,
    Completed,
    /** Something only the user can fix (no space, file gone). A lost connection never ends up here. */
    Failed,
}

/** A video downloaded, or being downloaded, to this phone. */
data class Download(
    val file: FileItem,
    val status: DownloadStatus,
    val received: Long,
    /** 0 = not known yet. */
    val total: Long,
    val bytesPerSecond: Long = 0,
    val error: String? = null,
    val addedAt: Long,
) {
    val id: Int get() = file.id
    val fraction: Float get() = if (total > 0) (received.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f

    /** Seconds left at the current speed, or null. */
    val secondsLeft: Long? get() = if (bytesPerSecond > 0 && total > received) (total - received) / bytesPerSecond else null
}

object DownloadRules {
    /**
     * The file's name on the phone: its id and the original extension (which
     * LibVLC goes by for a few formats). Not the title: that can be renamed.
     */
    fun fileName(file: FileItem): String {
        val extension = file.originalName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return "${file.id}." + extension.takeIf { it.length in 1..5 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }.orEmpty().ifEmpty { "bin" }
    }

    /** [start] is null for "bytes *&#47;1000" (the 416 answer), [total] for an unknown size. */
    data class ContentRange(val start: Long?, val total: Long?)

    private val rangeRx = Regex("""bytes\s+(?:(\d+)-\d+|\*)/(\d+|\*)""")

    fun parseContentRange(header: String?): ContentRange? {
        val match = rangeRx.matchEntire(header?.trim() ?: return null) ?: return null
        return ContentRange(match.groupValues[1].toLongOrNull(), match.groupValues[2].toLongOrNull())
    }

    /** Wait before trying again after the [failures]th failure in a row: 2, 4, 8, 16, 30 s. */
    fun retryDelayMs(failures: Int): Long = (1L shl failures.coerceIn(1, 5)).coerceAtMost(30) * 1000
}
