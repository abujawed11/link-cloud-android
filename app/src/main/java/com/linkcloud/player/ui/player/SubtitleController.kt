package com.linkcloud.player.ui.player

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.MainThread
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiException
import com.linkcloud.player.data.api.SavedSubtitle
import com.linkcloud.player.data.subtitles.SubtitleSync
import com.linkcloud.player.player.Track
import com.linkcloud.player.player.VlcPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** An external subtitle file attached to the player, as LibVLC's track [trackId]. */
data class ExternalSubtitle(
    val trackId: Int,
    val label: String,
    /** Taken off the menu: LibVLC can't detach a track, so it only stays hidden. */
    val removed: Boolean = false,
)

/** One line of the subtitle menu. */
data class SubtitleOption(val trackId: Int, val name: String, val removable: Boolean)

/** LibVLC's subtitle tracks as the menu shows them: external files under their file name, removed ones left out. */
fun subtitleOptions(tracks: List<Track>, external: List<ExternalSubtitle>): List<SubtitleOption> {
    val byTrack = external.associateBy { it.trackId }
    return tracks.mapNotNull { track ->
        val file = byTrack[track.id]
        when {
            file == null -> SubtitleOption(track.id, track.name, removable = false)
            file.removed -> null
            else -> SubtitleOption(track.id, file.label, removable = true)
        }
    }.let { options -> if (options.all { it.trackId == -1 }) emptyList() else options } // "Off" alone is no choice
}

/**
 * The video's subtitles in one open player (port of the subtitle half of the
 * Windows app's PlayerControlsWindow): the files saved on the server plus any
 * loaded here, and which subtitle is on.
 *
 * External files are attached to the running player one at a time, so the
 * track that appears is known to be that file's, and again after every
 * [onRestarting] (a new Media has none). Main thread only.
 */
@MainThread
class SubtitleController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val fileId: Int,
    private val sync: SubtitleSync,
) {
    private class Sub(val label: String, val uri: Uri, var saved: SavedSubtitle?) {
        var attached = false
        var trackId: Int? = null
        var tracksBefore: Set<Int> = emptySet()
        var removed = false
    }

    var player: VlcPlayer? = null

    private val _external = MutableStateFlow<List<ExternalSubtitle>>(emptyList())
    val external: StateFlow<List<ExternalSubtitle>> = _external.asStateFlow()

    private val subs = mutableListOf<Sub>()

    /** Fetched while the stream opens; attached once it plays. */
    private val savedOnServer = scope.async { sync.load(fileId) }
    private var savedMerged = false

    /** The user's choice: an embedded track (or -1 = Off), or one of the external files. */
    var chosenEmbedded: Int? = null
        private set
    private var chosenExternal: Sub? = null

    /** The server's selected subtitle, as last known. */
    private var serverSelectedId: Int? = null

    private val attachLock = Mutex()
    private var tracksStarted = false
    /** The stream's own tracks are listed, so a new track is an attached file's. */
    private var tracksReady = false
    /** Bumped on every reopen: work for the old Media stops. */
    private var generation = 0
    private var closed = false

    fun close() {
        closed = true
        player = null
    }

    /** The stream is being (re)opened: every track id is void. */
    fun onRestarting() {
        generation++
        tracksStarted = false
        tracksReady = false
        subs.removeAll { it.removed }
        subs.forEach {
            it.attached = false
            it.trackId = null
        }
        publish()
    }

    /** Playing (also after every pause): sets the tracks up once per open. */
    fun onPlaying() {
        if (tracksStarted) return
        tracksStarted = true
        scope.launch { setUpTracks(generation) }
    }

    /** A track that showed up later than [attach] waited for it. */
    fun onTracksChanged() {
        if (attachLock.isLocked) return // attach() is looking itself
        val late = subs.firstOrNull { it.attached && it.trackId == null && !it.removed } ?: return
        val known = subs.mapNotNullTo(HashSet()) { it.trackId }
        late.trackId = (currentTrackIds() - late.tracksBefore - known).maxOrNull() ?: return
        publish()
        if (chosenExternal === late) late.trackId?.let { player?.selectSubtitle(it) }
    }

    private suspend fun setUpTracks(gen: Int) {
        var waited = 0L
        while (player?.state?.value?.let { it.audioTracks.isEmpty() && it.subtitleTracks.isEmpty() } == true && waited < TRACKS_WAIT_MS) {
            delay(300)
            waited += 300
            if (isStale(gen)) return
        }
        tracksReady = true
        mergeSaved(savedOnServer.await())
        if (isStale(gen)) return

        val before = player?.state?.value?.subtitleTrack
        if (!attachAll(gen)) return
        val p = player ?: return
        val external = chosenExternal?.trackId
        val embedded = chosenEmbedded
        when {
            external != null -> p.selectSubtitle(external)
            chosenExternal != null -> Unit // no track yet: onTracksChanged
            embedded != null -> p.selectSubtitle(embedded)
            // Attaching must not change what the user didn't choose.
            before != null && p.state.value.subtitleTrack != before -> p.selectSubtitle(before)
        }
    }

    private fun mergeSaved(saved: List<SubtitleSync.Local>) {
        if (savedMerged) return
        savedMerged = true
        for (local in saved) {
            if (subs.any { it.saved?.id == local.subtitle.id }) continue
            val sub = Sub(local.subtitle.label, Uri.fromFile(local.file), local.subtitle)
            subs += sub
            if (!local.subtitle.selected) continue
            val nothingChosen = chosenEmbedded == null && chosenExternal == null
            if (serverSelectedId == null) serverSelectedId = local.subtitle.id
            if (nothingChosen) chosenExternal = sub
            // Off or an embedded track was picked while this loaded: that counts next time too.
            else if (chosenEmbedded != null) saveSelected(null)
        }
    }

    /** Attaches every file not attached yet. False when the work went stale (closed, or the stream was reopened). */
    private suspend fun attachAll(gen: Int): Boolean = attachLock.withLock {
        for (sub in subs.toList()) {
            if (isStale(gen)) return@withLock false
            if (sub.attached || sub.removed) continue
            sub.tracksBefore = currentTrackIds()
            player?.addSubtitle(sub.uri)
            sub.attached = true
            var waited = 0L
            while (sub.trackId == null && waited < ATTACH_WAIT_MS) {
                delay(100)
                waited += 100
                if (isStale(gen)) return@withLock false
                sub.trackId = (currentTrackIds() - sub.tracksBefore).maxOrNull()
            }
            if (sub.trackId == null) AppLog.write(SubtitleSync.LOG, "file $fileId: no track appeared for ${sub.label}")
            publish()
        }
        !isStale(gen)
    }

    private fun isStale(gen: Int) = closed || gen != generation

    private fun currentTrackIds(): Set<Int> = player?.subtitleTrackIds().orEmpty()

    private fun publish() {
        _external.value = subs.mapNotNull { sub -> sub.trackId?.let { ExternalSubtitle(it, sub.label, sub.removed) } }
    }

    // ───────────────────────── The user's choices ─────────────────────────

    /** [trackId] -1 = Off. Remembered on the server: a saved file turns on by itself next time, anything else doesn't. */
    fun select(trackId: Int) {
        val file = subs.firstOrNull { it.trackId == trackId }
        chosenExternal = file
        chosenEmbedded = if (file == null) trackId else null
        player?.selectSubtitle(trackId)
        if (file == null) saveSelected(null)
        else file.saved?.let { saveSelected(it.id) } // still uploading: the upload selects it
    }

    private fun saveSelected(subtitleId: Int?) {
        if (subtitleId == serverSelectedId) return
        serverSelectedId = subtitleId
        sync.select(fileId, subtitleId)
    }

    /**
     * A file picked with the system file picker: shown right away, then saved
     * on the server for other devices. [onResult] gets a message for the user.
     */
    fun addFile(uri: Uri, onResult: (String) -> Unit) {
        scope.launch {
            val (name, file) = try {
                withContext(Dispatchers.IO) { copy(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write(SubtitleSync.LOG, "file $fileId: could not read the picked file: $e")
                onResult("Couldn't load that file.")
                return@launch
            }
            val sub = Sub(name, Uri.fromFile(file), saved = null)
            subs += sub
            chosenEmbedded = null
            chosenExternal = sub
            if (SubtitleSync.canSave(name)) upload(sub, file, onResult)
            else onResult("Loaded on this phone only: just .srt, .ass, .ssa and .vtt files are saved for other devices.")

            // Until the stream's own tracks are known, leave it to setUpTracks.
            if (tracksReady && attachAll(generation) && chosenExternal === sub) {
                sub.trackId?.let { player?.selectSubtitle(it) }
            }
        }
    }

    private fun upload(sub: Sub, file: File, onResult: (String) -> Unit) {
        sync.upload(fileId, sub.label, file) uploaded@{ result ->
            val saved = result.getOrElse { error ->
                val why = when (error) {
                    is ApiException -> error.message ?: "server error"
                    is IOException -> "can't reach the server"
                    else -> error.message ?: error.javaClass.simpleName
                }
                if (!closed) onResult("Loaded, but not saved for other devices: $why")
                return@uploaded
            }
            sub.saved = saved
            serverSelectedId = saved.id // the server selects a new upload
            if (sub.removed) { // removed while it was uploading
                serverSelectedId = null
                sync.delete(fileId, saved)
                return@uploaded
            }
            // Something else was picked while it uploaded: tell the server that instead.
            val chosen = chosenExternal
            if (chosen !== sub && (chosen == null || chosen.saved != null)) saveSelected(chosen?.saved?.id)
            if (!closed) onResult("Subtitle saved. It will load on all your devices.")
        }
    }

    /** Takes an external file off the menu, and off the server for every device. */
    fun remove(trackId: Int) {
        val sub = subs.firstOrNull { it.trackId == trackId } ?: return
        sub.removed = true
        if (player?.state?.value?.subtitleTrack == trackId) player?.selectSubtitle(-1)
        if (chosenExternal === sub) {
            chosenExternal = null
            chosenEmbedded = -1 // stays off after a reconnect too
        }
        sub.saved?.let { saved ->
            if (serverSelectedId == saved.id) serverSelectedId = null
            sync.delete(fileId, saved)
        } // else still uploading: upload() removes it once it's saved
        publish()
    }

    /** The picked file's name and a copy in the app's cache (LibVLC can't read content:// URIs). */
    private fun copy(uri: Uri): Pair<String, File> {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "subtitles.srt"
        val dir = File(context.cacheDir, "subtitles/local").apply { mkdirs() }
        // The end of the name is kept: LibVLC goes by the extension.
        val target = File(dir, "${fileId}_" + name.replace(Regex("""[^\w.\- ]"""), "_").takeLast(80))
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            ?: throw IOException("can't open $uri")
        return name to target
    }

    private companion object {
        /** How long to wait for LibVLC to list the stream's own tracks. */
        const val TRACKS_WAIT_MS = 6_000L
        /** How long to wait for an attached file's track. */
        const val ATTACH_WAIT_MS = 3_000L
    }
}
