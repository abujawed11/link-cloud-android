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
    /** Watch state, when listed with `?include=state` (null = never played or marked). */
    val state: FileState? = null,
) {
    val hasDisplayName: Boolean get() = !displayName.isNullOrBlank()

    val isVideo: Boolean get() = mimeType.orEmpty().startsWith("video/")
    val isAudio: Boolean get() = mimeType.orEmpty().startsWith("audio/")

    /** Something the player can open. Unknown types are tried too (the server may not know every container). */
    val isPlayable: Boolean
        get() = mimeType.isNullOrEmpty() || isVideo || isAudio || mimeType == "application/octet-stream"
}

@Serializable
internal data class LoginRequest(val email: String, val password: String)

@Serializable
internal data class UserEnvelope(val user: User)

@Serializable
internal data class FilesEnvelope(val files: List<FileItem> = emptyList())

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
