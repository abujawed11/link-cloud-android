package com.linkcloud.player.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// JSON shapes of the link-cloud API (same fields the Windows app reads,
// Models/*.cs). Dates stay ISO-8601 strings as the server sends them; see
// [com.linkcloud.player.data.library.Dates] to compare or format them.

@Serializable
data class User(
    val id: Int = 0,
    val email: String = "",
    val role: String = "",
)

/** A file's watch state (resume point, watched, My List), as the server stores it. */
@Serializable
data class FileState(
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val watched: Boolean = false,
    val favorite: Boolean = false,
    /** Orders Continue Watching (most recent first). */
    @SerialName("last_watched_at") val lastWatchedAt: String? = null,
    /** Client time of the last resume-point write (last-write-wins on the server). */
    @SerialName("progress_updated_at") val progressUpdatedAt: String? = null,
)

/** Resolution, codecs and languages read by the server's FFprobe (docs/library-thumbnails.md). */
@Serializable
data class MediaInfo(
    val width: Int? = null,
    val height: Int? = null,
    val videoCodec: String? = null,
    val audio: List<MediaTrack> = emptyList(),
    val subtitles: List<MediaTrack> = emptyList(),
)

@Serializable
data class MediaTrack(
    val codec: String? = null,
    /** ISO 639 code from the file's tags, or null. */
    val language: String? = null,
    val channels: Int? = null,
)

@Serializable
data class FileItem(
    val id: Int,
    @SerialName("original_name") val originalName: String = "",
    /** Name the user gave it (rename); null = use [originalName]. */
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    /** "none" | "queued" | "processing" | "ready" | "failed" (thumbnail + media info). */
    @SerialName("media_status") val mediaStatus: String = "none",
    @SerialName("media_info") val mediaInfo: MediaInfo? = null,
    /** When the thumbnail was made; null = no thumbnail. Part of its cache key. */
    @SerialName("thumb_generated_at") val thumbGeneratedAt: String? = null,
    /** Seek-bar previews: "none" | "queued" | "processing" | "ready" | "failed". */
    @SerialName("storyboard_status") val storyboardStatus: String = "none",
    /** Show set by hand: null = automatic (read from the name), "" = not part of any show, text = in this show. */
    @SerialName("series_name") val seriesName: String? = null,
    /** Season and episode set by hand; null = from the name. */
    @SerialName("series_season") val seriesSeason: Int? = null,
    @SerialName("series_episode") val seriesEpisode: Int? = null,
    /** Watch state, when listed with `?include=state` (null = never played or marked). */
    val state: FileState? = null,
    /** In the Trash: when it was deleted, and when the server deletes it for good. */
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("purge_at") val purgeAt: String? = null,
) {
    val hasDisplayName: Boolean get() = !displayName.isNullOrBlank()

    val isVideo: Boolean get() = mimeType.orEmpty().startsWith("video/")
    val isAudio: Boolean get() = mimeType.orEmpty().startsWith("audio/")

    /** Something the player can open. Unknown types are tried too (the server may not know every container). */
    val isPlayable: Boolean
        get() = mimeType.isNullOrEmpty() || isVideo || isAudio || mimeType == "application/octet-stream"
}

/**
 * One file's show, set by hand. [seriesName]: null = automatic (read from the
 * name), "" = not part of any show, text = in this show. Season and episode:
 * null = from the name.
 */
data class SeriesAssignment(val fileId: Int, val seriesName: String?, val season: Int?, val episode: Int?) {
    companion object {
        /** What the file has now, for Undo. */
        fun current(file: FileItem) = SeriesAssignment(file.id, file.seriesName, file.seriesSeason, file.seriesEpisode)
    }
}

/** A share link (port of the Windows app's Models/ShareLink.cs). */
@Serializable
data class ShareLink(
    val id: Int,
    @SerialName("file_id") val fileId: Int = 0,
    @SerialName("allow_download") val allowDownload: Boolean = false,
    /** null = never expires. */
    @SerialName("expires_at") val expiresAt: String? = null,
    val hits: Int = 0,
    @SerialName("created_at") val createdAt: String? = null,
    /** Only when the link is created: the server keeps just a hash of the token. */
    val url: String? = null,
    @SerialName("download_url") val downloadUrl: String? = null,
)

/** The Trash and how long the server keeps things in it. */
data class TrashList(val files: List<FileItem>, val retentionDays: Int)

/** A seek-bar preview's index.json (docs/seek-preview-thumbnails.md): tiles of [tileWidth]×[tileHeight] in sprite sheets. */
@Serializable
data class StoryboardManifest(
    val version: Int = 0,
    val intervalSec: Double = 0.0,
    val tileWidth: Int = 0,
    val tileHeight: Int = 0,
    val columns: Int = 0,
    val rows: Int = 0,
    val count: Int = 0,
    val durationSec: Double = 0.0,
    val sheets: Int = 0,
) {
    val isValid: Boolean
        get() = intervalSec > 0 && tileWidth > 0 && tileHeight > 0 && columns > 0 && rows > 0 && count > 0 && sheets > 0

    /** Frame index for a time, clamped to the frames that exist. */
    fun indexAt(ms: Long): Int = kotlin.math.floor(ms / 1000.0 / intervalSec).toInt().coerceIn(0, count - 1)

    fun sheetOf(index: Int): Int = index / (columns * rows)

    /** The tile's top-left pixel inside its sheet. */
    fun tileX(index: Int): Int = index % (columns * rows) % columns * tileWidth
    fun tileY(index: Int): Int = index % (columns * rows) / columns * tileHeight
}

/** A `library` live event: files added, changed or removed (on any device, or by this app). */
@Serializable
data class LibraryEvent(
    /** added | updated | removed */
    val type: String = "",
    @SerialName("file_ids") val fileIds: List<Int> = emptyList(),
    /** download | hls | upload | restore | rename | series | trash | delete */
    val reason: String? = null,
)

/** An external subtitle file saved on the server for one video, so every device gets it. Its content never changes. */
@Serializable
data class SavedSubtitle(
    val id: Int,
    /** The file name it was loaded from, e.g. "Movie.en.srt". */
    val label: String = "",
    /** srt, ass, ssa or vtt. */
    val format: String = "srt",
    /** The one the player turns on by itself (at most one per video). */
    val selected: Boolean = false,
)

@Serializable
internal data class SubtitlesEnvelope(val subtitles: List<SavedSubtitle> = emptyList())

@Serializable
internal data class SubtitleEnvelope(val subtitle: SavedSubtitle)

@Serializable
internal data class LoginRequest(val email: String, val password: String)

@Serializable
internal data class UserEnvelope(val user: User)

@Serializable
internal data class FilesEnvelope(val files: List<FileItem> = emptyList())

@Serializable
internal data class FileEnvelope(val file: FileItem)

@Serializable
internal data class TrashEnvelope(
    val files: List<FileItem> = emptyList(),
    @SerialName("retention_days") val retentionDays: Int = 30,
)

@Serializable
internal data class BulkEnvelope(val ids: List<Int> = emptyList())

@Serializable
internal data class SharesEnvelope(val shares: List<ShareLink> = emptyList())

@Serializable
internal data class StateEnvelope(val state: FileState? = null)

@Serializable
internal data class ErrorEnvelope(val error: String? = null)

/**
 * An error answer from the server ([statusCode] set) or a request that
 * couldn't be made (no server configured). Network failures stay IOExceptions.
 */
class ApiException(message: String, val statusCode: Int? = null) : Exception(message) {
    val isUnauthorized: Boolean get() = statusCode == 401
}
