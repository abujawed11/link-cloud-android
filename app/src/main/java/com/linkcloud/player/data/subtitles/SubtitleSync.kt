package com.linkcloud.player.data.subtitles

import android.content.Context
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.api.SavedSubtitle
import com.linkcloud.player.data.auth.AuthRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * External subtitle files saved on the server, per video (port of the Windows
 * app's SubtitleSync). Loading one uploads it, so every device gets it next
 * time; copies are cached (a saved subtitle never changes), so reopening a
 * video downloads nothing, and a downloaded video has its subtitles offline.
 */
@Singleton
class SubtitleSync @Inject constructor(
    @ApplicationContext context: Context,
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val json: Json,
) {
    /** A saved subtitle and its copy on this phone. */
    data class Local(val subtitle: SavedSubtitle, val file: File)

    private val cache = File(context.cacheDir, "subtitles")

    // Outlives the player screen: leaving right after loading a file still saves it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Changes reach the server one at a time, in the order they were made
    // (an upload also selects, so a later choice must not overtake it).
    private val writes = Mutex()

    /** The video's saved subtitles, each with a local copy. Ones that can't be fetched are left out; never throws. */
    suspend fun load(fileId: Int): List<Local> = try {
        val saved = list(fileId)
        val local = saved.filter { it.format.lowercase(Locale.ROOT) in FORMATS }.mapNotNull { sub ->
            try {
                Local(sub, fetch(fileId, sub))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write(LOG, "file $fileId: could not fetch subtitle ${sub.id}: $e")
                null
            }
        }
        withContext(Dispatchers.IO) { removeStale(fileId, saved) }
        local
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.write(LOG, "file $fileId: could not load saved subtitles: $e")
        emptyList()
    }

    /** The server's list, or while it can't be reached the one it gave last time. */
    private suspend fun list(fileId: Int): List<SavedSubtitle> {
        val index = File(File(cache, fileId.toString()), INDEX)
        val saved = try {
            auth.authorized { api.getSubtitles(fileId) }
        } catch (e: IOException) {
            return withContext(Dispatchers.IO) {
                if (!index.exists()) throw e
                json.decodeFromString(ListSerializer(SavedSubtitle.serializer()), index.readText())
            }
        }
        withContext(Dispatchers.IO) {
            runCatching {
                if (saved.isEmpty()) index.delete()
                else store(index, json.encodeToString(ListSerializer(SavedSubtitle.serializer()), saved).encodeToByteArray())
            }
        }
        return saved
    }

    /** Saves a subtitle file on the server, where it becomes the selected one. [done] runs on the main thread. */
    fun upload(fileId: Int, name: String, file: File, done: (Result<SavedSubtitle>) -> Unit) {
        write("save $name", onError = { done(Result.failure(it)) }) {
            val bytes = withContext(Dispatchers.IO) { file.readBytes() }
            val saved = auth.authorized { api.uploadSubtitle(fileId, name, bytes) }
            // Only a cache: if this fails it is downloaded next time instead.
            withContext(Dispatchers.IO) { runCatching { store(cached(fileId, saved), bytes) } }
            done(Result.success(saved))
        }
    }

    /** Which saved subtitle turns on by itself next time; null = none. */
    fun select(fileId: Int, subtitleId: Int?) = write("select $subtitleId") {
        auth.authorized { api.selectSubtitle(fileId, subtitleId) }
    }

    fun delete(fileId: Int, subtitle: SavedSubtitle) = write("remove ${subtitle.id}") {
        auth.authorized { api.deleteSubtitle(fileId, subtitle.id) }
        withContext(Dispatchers.IO) { cached(fileId, subtitle).delete() }
    }

    private fun write(what: String, onError: (Exception) -> Unit = {}, block: suspend () -> Unit) {
        scope.launch {
            try {
                writes.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write(LOG, "could not $what: $e")
                onError(e)
            }
        }
    }

    private suspend fun fetch(fileId: Int, sub: SavedSubtitle): File {
        val target = cached(fileId, sub)
        if (withContext(Dispatchers.IO) { target.exists() }) return target
        val bytes = auth.authorized { api.subtitleBytes(fileId, sub.id) }
        withContext(Dispatchers.IO) { store(target, bytes) }
        return target
    }

    private fun cached(fileId: Int, sub: SavedSubtitle) =
        File(File(cache, fileId.toString()), "${sub.id}.${sub.format.lowercase(Locale.ROOT)}")

    /** Written under another name first, so a half-written file is never taken for the cached copy. */
    private fun store(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) throw IOException("can't write ${target.name}")
    }

    /** Copies of subtitles removed on another device. */
    private fun removeStale(fileId: Int, saved: List<SavedSubtitle>) {
        val keep = saved.map { cached(fileId, it) }.toSet() + File(File(cache, fileId.toString()), INDEX)
        File(cache, fileId.toString()).listFiles()?.forEach { if (it !in keep) it.delete() }
    }

    companion object {
        const val LOG = "subtitles.log"
        private const val INDEX = "index.json"
        private val FORMATS = setOf("srt", "ass", "ssa", "vtt")

        /** Whether the server can save this file (by its extension). */
        fun canSave(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in FORMATS
    }
}
