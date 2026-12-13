package com.linkcloud.player.data.api

import com.linkcloud.player.core.net.SessionCookieJar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
 * [SessionCookieJar].
 */
@Singleton
class ApiClient @Inject constructor(
    private val http: OkHttpClient,
    private val cookies: SessionCookieJar,
    private val json: Json,
) {
    @Volatile
    var baseUrl: HttpUrl? = null
        private set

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

    suspend fun getFiles(includeState: Boolean = true): List<FileItem> = withContext(Dispatchers.IO) {
        val url = requireBase().resolve(if (includeState) "/api/files?include=state" else "/api/files")!!
        http.newCall(Request.Builder().url(url).build()).execute().use { res ->
            ensureSuccess(res)
            json.decodeFromString(FilesEnvelope.serializer(), res.body.string()).files
        }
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

    private fun parseServerUrl(server: String): HttpUrl {
        var text = server.trim().trimEnd('/')
        if (!text.startsWith("http://", true) && !text.startsWith("https://", true)) text = "https://$text"
        return text.toHttpUrlOrNull() ?: throw ApiException("Invalid server address")
    }

    private fun ensureSuccess(res: Response) {
        if (res.isSuccessful) return
        val serverMessage = runCatching {
            json.decodeFromString(ErrorEnvelope.serializer(), res.body.string()).error
        }.getOrNull()
        throw ApiException(serverMessage?.takeIf { it.isNotBlank() } ?: "Request failed (${res.code})", res.code)
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
