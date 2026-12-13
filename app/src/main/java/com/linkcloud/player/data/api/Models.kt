package com.linkcloud.player.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// JSON shapes of the link-cloud API (same fields the Windows app reads).
// Only what's used so far; more fields are added as features need them.

@Serializable
data class User(
    val id: Int = 0,
    val email: String = "",
    val name: String? = null,
)

@Serializable
data class FileState(
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val watched: Boolean = false,
    val favorite: Boolean = false,
)

@Serializable
data class FileItem(
    val id: Int,
    @SerialName("original_name") val originalName: String = "",
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val state: FileState? = null,
) {
    val title: String get() = displayName?.takeIf { it.isNotBlank() } ?: originalName

    val isPlayable: Boolean
        get() = mimeType.isNullOrEmpty() || mimeType.startsWith("video/") || mimeType.startsWith("audio/") ||
            mimeType == "application/octet-stream"
}

@Serializable
internal data class LoginRequest(val email: String, val password: String)

@Serializable
internal data class UserEnvelope(val user: User)

@Serializable
internal data class FilesEnvelope(val files: List<FileItem> = emptyList())

@Serializable
internal data class ErrorEnvelope(val error: String? = null)

class ApiException(message: String, val statusCode: Int? = null) : Exception(message)
