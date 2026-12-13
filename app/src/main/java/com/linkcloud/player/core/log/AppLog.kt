package com.linkcloud.player.core.log

import android.content.Context
import android.util.Log
import java.io.File
import java.time.OffsetDateTime
import java.util.concurrent.Executors

/**
 * Small file logger, like the Windows app's AppLog: one file per area
 * (app.log, stream.log, vlc.log) in the app's private files folder.
 *
 * - Writes happen on one background thread, never on the caller's.
 * - Each file is capped at [MAX_BYTES]; when it grows past that, the older
 *   half is dropped.
 * - The login token is redacted from every line (stream URLs carry it as
 *   `?token=`), so logs can be shared safely.
 */
object AppLog {
    private const val TAG = "LinkCloud"
    private const val MAX_BYTES = 5L * 1024 * 1024

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "AppLog").apply { isDaemon = true } }
    private val tokenInQuery = Regex("""(token=)[^&\s"']+""", RegexOption.IGNORE_CASE)
    private val tokenInJson = Regex(""""token"\s*:\s*"[^"]*"""", RegexOption.IGNORE_CASE)

    @Volatile private var dir: File? = null

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
    }

    /** All log files, for "Share logs". */
    fun files(): List<File> = dir?.listFiles()?.filter { it.isFile }.orEmpty()

    fun redact(text: String): String =
        text.replace(tokenInQuery, "$1***").replace(tokenInJson, "\"token\":\"***\"")

    fun write(file: String, message: String) {
        val line = "[${OffsetDateTime.now()}] ${redact(message)}"
        Log.i(TAG, "$file: $line")
        val folder = dir ?: return
        writer.execute {
            try {
                val target = File(folder, file)
                if (target.length() > MAX_BYTES) trim(target)
                target.appendText(line + "\n")
            } catch (e: Exception) {
                Log.w(TAG, "log write failed", e)
            }
        }
    }

    private fun trim(file: File) {
        val text = file.readText()
        val keepFrom = text.indexOf('\n', text.length / 2).takeIf { it >= 0 } ?: return file.writeText("")
        file.writeText(text.substring(keepFrom + 1))
    }
}
