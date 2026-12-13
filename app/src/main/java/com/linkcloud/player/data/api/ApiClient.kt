package com.linkcloud.player.data.api

import com.linkcloud.player.core.net.SessionCookieJar
import com.linkcloud.player.data.library.Dates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin wrapper around the link-cloud backend's HTTP API (port of the
 * Windows app's ApiClient.cs). Auth is the server's `token` cookie, kept by
 * [SessionCookieJar]. Signing in again after a 401 is
 * [com.linkcloud.player.data.auth.AuthRepository]'s job, not this class's.
 */
@Singleton
class ApiClient @Inject constructor(
    private val http: OkHttpClient,
    private val cookies: SessionCookieJar,
    private val json: Json,
) {
    /** The server in use; null before sign-in. */
    @Volatile
    var baseUrl: HttpUrl? = null
        private set

    /** Points the client at a server without signing in (a saved session at start-up). */
    fun useServer(server: String) {
        baseUrl = parseServerUrl(server)
    }

    fun forgetServer() {
        baseUrl = null
    }

    /** Signs in to [server]; on success the client uses that server from now on. */
    suspend fun login(server: String, email: String, password: String): User = withContext(Dispatchers.IO) {
        val base = parseServerUrl(server)
        val body = json.encodeToString(LoginRequest.serializer(), LoginRequest(email.trim(), password))
            .toRequestBody(JSON)
        val request = Request.Builder().url(base.resolve("/api/auth/login")!!).post(body).build()
        http.newCall(request).execute().use { res ->
            ensureSuccess(res)
            baseUrl = base
            json.decodeFromString(UserEnvelope.serializer(), res.body.string()).user
        }
    }

    /** The signed-in user, or null when the session has expired (401). */
    suspend fun me(): User? = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url("/api/auth/me")).build()).execute().use { res ->
            if (res.code == 401) return@use null
            ensureSuccess(res)
            json.decodeFromString(UserEnvelope.serializer(), res.body.string()).user
        }
    }

    /** Best effort: tells the server to end the session. Failures are ignored. */
    suspend fun logout() = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url("/api/auth/logout")).post(ByteArray(0).toRequestBody()).build()
            http.newCall(request).execute().close()
        }
        Unit
    }

    suspend fun getFiles(includeState: Boolean = true): List<FileItem> = withContext(Dispatchers.IO) {
        getFilesAt(if (includeState) "/api/files?include=state" else "/api/files")
    }

    /**
     * Just these files (the user's own, not trashed), for a live update. An id
     * missing from the answer means the file is gone or in the Trash. The
     * server takes at most 200 ids per call; longer lists are split.
     */
    suspend fun getFiles(ids: Collection<Int>, includeState: Boolean = true): List<FileItem> = withContext(Dispatchers.IO) {
        ids.distinct().chunked(200).flatMap { chunk ->
            getFilesAt("/api/files?ids=${chunk.joinToString(",")}" + if (includeState) "&include=state" else "")
        }
    }

    private fun getFilesAt(pathAndQuery: String): List<FileItem> =
        http.newCall(Request.Builder().url(url(pathAndQuery)).build()).execute().use { res ->
            ensureSuccess(res)
            json.decodeFromString(FilesEnvelope.serializer(), res.body.string()).files
        }

    // ───────── Watch state (feature-roadmap.md, Phase 2) ─────────
    // Each returns the state the server ended up with - which is another
    // device's, if this write was older (last-write-wins on client_updated_at).

    /** PUT /api/files/:id/state. Position 0 = "Remove from Continue Watching". Dates are ISO-8601. */
    suspend fun putProgress(
        fileId: Int,
        positionMs: Long,
        durationMs: Long,
        clientUpdatedAt: String,
        lastWatchedAt: String?,
    ): FileState? = sendState(
        "PUT",
        fileId,
        buildJsonObject {
            put("position_ms", positionMs)
            put("duration_ms", durationMs)
            put("client_updated_at", clientUpdatedAt)
            if (lastWatchedAt != null) put("last_watched_at", lastWatchedAt)
        },
    )

    /** PATCH /api/files/:id/state: watched and/or favourite; null leaves a flag as it is. */
    suspend fun patchState(fileId: Int, watched: Boolean?, favorite: Boolean?, clientUpdatedAt: String): FileState? =
        sendState(
            "PATCH",
            fileId,
            buildJsonObject {
                put("client_updated_at", clientUpdatedAt)
                if (watched != null) put("watched", watched)
                if (favorite != null) put("favorite", favorite)
            },
        )

    private suspend fun sendState(method: String, fileId: Int, body: JsonObject): FileState? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url("/api/files/$fileId/state"))
            .method(method, body.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { res ->
            ensureSuccess(res)
            json.decodeFromString(StateEnvelope.serializer(), res.body.string()).state
        }
    }

    /**
     * The thumbnail's URL, or null when the file has none. `v` names this exact
     * version, so the image can be cached for good and a regenerated thumbnail
     * gets a new URL (same as the Windows app's ThumbnailCache).
     */
    fun thumbnailUrl(file: FileItem): String? {
        val base = baseUrl ?: return null
        val generated = file.thumbGeneratedAt ?: return null
        return base.newBuilder()
            .encodedPath("/api/files/${file.id}/thumbnail")
            .addQueryParameter("v", Dates.thumbnailVersion(generated))
            .build()
            .toString()
    }

    /** The login cookie's raw JWT, for consumers that can't use OkHttp's cookies (LibVLC). */
    fun authToken(): String? = baseUrl?.let { cookies.value(it, "token") }

    /**
     * Stream URL with the token as a query parameter (the server accepts it on
     * this route). Contains the login token: never share or log it unredacted.
     */
    fun buildStreamUrl(fileId: Int): String {
        val builder = requireBase().newBuilder().encodedPath("/api/files/$fileId/stream")
        authToken()?.let { builder.addQueryParameter("token", it) }
        return builder.build().toString()
    }

    private fun requireBase(): HttpUrl = baseUrl ?: throw ApiException("Not signed in")

    private fun url(pathAndQuery: String): HttpUrl = requireBase().resolve(pathAndQuery)!!

    private fun ensureSuccess(res: Response) {
        if (res.isSuccessful) return
        val serverMessage = runCatching {
            json.decodeFromString(ErrorEnvelope.serializer(), res.body.string()).error
        }.getOrNull()
        throw ApiException(serverMessage?.takeIf { it.isNotBlank() } ?: "Request failed (${res.code})", res.code)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** "example.com" → https://example.com; trailing slashes dropped. Throws on nonsense. */
        fun parseServerUrl(server: String): HttpUrl {
            var text = server.trim().trimEnd('/')
            if (!text.startsWith("http://", true) && !text.startsWith("https://", true)) text = "https://$text"
            return text.toHttpUrlOrNull() ?: throw ApiException("Invalid server address")
        }
    }
}
