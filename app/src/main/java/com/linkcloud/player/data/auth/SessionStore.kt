package com.linkcloud.player.data.auth

import android.content.Context
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.core.security.SecureFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The saved login (port of the Windows app's CredentialStore, DPAPI →
 * Android Keystore). Server and email are always kept, to fill in the login
 * form; the password only with "Remember me".
 */
@Serializable
data class SavedSession(
    val serverUrl: String,
    val email: String,
    /** Null unless "Remember me" was ticked. */
    val password: String? = null,
) {
    val remembered: Boolean get() = !password.isNullOrEmpty()
}

@Singleton
class SessionStore @Inject constructor(
    @ApplicationContext context: Context,
    private val json: Json,
) {
    private val file = SecureFile(File(context.filesDir, "secure/session.bin"))

    suspend fun load(): SavedSession? = withContext(Dispatchers.IO) {
        val bytes = file.read() ?: return@withContext null
        try {
            json.decodeFromString(SavedSession.serializer(), bytes.decodeToString())
        } catch (e: Exception) {
            AppLog.write("app.log", "saved session unreadable, ignored: ${e.javaClass.simpleName}")
            null
        }
    }

    suspend fun save(session: SavedSession) = withContext(Dispatchers.IO) {
        file.write(json.encodeToString(SavedSession.serializer(), session).encodeToByteArray())
    }

    /** Forgets the password but keeps server and email for the login form (Sign out). */
    suspend fun forgetPassword() {
        val saved = load() ?: return
        save(saved.copy(password = null))
    }
}
