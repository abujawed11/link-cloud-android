package com.linkcloud.player.ui.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.progress.ProgressSync
import com.linkcloud.player.player.PlayerEngine
import com.linkcloud.player.player.VideoScale
import com.linkcloud.player.player.VlcEvent
import com.linkcloud.player.player.VlcPlayer
import com.linkcloud.player.player.VlcState
import com.linkcloud.player.ui.PlayerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import javax.inject.Inject

/** Choices the user made in the player (kept across reconnects). */
data class PlayerSettings(
    val hardware: Boolean = true,
    val rate: Float = 1f,
    /** Temporary 2x while a long-press is held. */
    val holdingFast: Boolean = false,
    val scale: VideoScale = VideoScale.Fit,
    val audioDelayMs: Long = 0,
    val subtitleDelayMs: Long = 0,
    val externalSubtitles: List<String> = emptyList(),
)

data class PlayerUi(
    val title: String,
    val vlc: VlcState = VlcState(),
    val settings: PlayerSettings = PlayerSettings(),
    /** "Connection lost - reconnecting…" (attempt n). */
    val reconnecting: Boolean = false,
    val error: String? = null,
    /** Shown on the error screen while hardware decoding is on. */
    val canTrySoftware: Boolean = false,
) {
    val loading: Boolean get() = error == null && (vlc.opening || reconnecting)
    val buffering: Float? get() = if (error == null && !vlc.opening) vlc.bufferingPercent else null
}

/**
 * The player screen's logic (port of the Windows app's PlayerView): opening
 * the stream, reconnecting after errors, saving watch progress, remembering
 * the user's track / speed / delay choices, and the long-pause audio fix.
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val engine: PlayerEngine,
    private val api: ApiClient,
    private val auth: AuthRepository,
    private val sync: ProgressSync,
) : ViewModel() {

    private val route: PlayerRoute = savedStateHandle.toRoute()
    val fileId: Int get() = route.fileId

    private val vlcState = MutableStateFlow(VlcState())
    private val settings = MutableStateFlow(PlayerSettings())
    private val status = MutableStateFlow(Status())

    private data class Status(val reconnecting: Boolean = false, val error: String? = null)

    val ui: StateFlow<PlayerUi> = combine(vlcState, settings, status) { v, s, st ->
        PlayerUi(
            title = route.title,
            vlc = v,
            settings = s,
            reconnecting = st.reconnecting,
            error = st.error,
            canTrySoftware = s.hardware,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, PlayerUi(route.title))

    private var player: VlcPlayer? = null
    private var view: VLCVideoLayout? = null
    private var opened = false
    private var cleared = false

    // Reconnects (PlayerView.OnEncounteredError): reopen at the last position,
    // with a growing delay; the budget resets after 15 s of good playback.
    private var reconnects = 0
    private var reconnectJob: Job? = null
    private var lastTimeMs = route.startMs
    private var restartedAtMs = route.startMs
    private var triedSoftware = false

    // The user's audio / subtitle choice, re-applied after a reconnect.
    private var chosenAudio: Int? = null
    private var chosenSubtitle: Int? = null
    private var reapplyUntil = 0L

    // Progress saving.
    private var lastSavedMs = -1L
    private var ended = false

    // Long-pause fix (PLAN.md 5.6).
    private var pausedAt: Long? = null
    private var audioRouteChanged = false

    // Stacked skips (double-tap +10, +20, +30…) count from the last target, not
    // from where the picture has got to.
    private var seekTarget: Long? = null
    private var seekTargetAt = 0L

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audioDevices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = routeChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = routeChanged()
    }

    init {
        audioManager.registerAudioDeviceCallback(audioDevices, Handler(Looper.getMainLooper()))
        viewModelScope.launch {
            try {
                val vlc = engine.get()
                if (cleared) return@launch
                val p = VlcPlayer(vlc)
                player = p
                p.setScale(settings.value.scale)
                launch { p.state.collect { onVlcState(it) } }
                launch { p.events.collect { onVlcEvent(it) } }
                startIfReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write("app.log", "LibVLC failed to start: $e")
                status.update { it.copy(error = "The player failed to start: ${e.message}") }
            }
        }
        // Record the position every 5 s while playing (ProgressSync decides when to send).
        viewModelScope.launch {
            while (true) {
                delay(PROGRESS_INTERVAL_MS)
                if (player?.isPlaying == true) saveProgress(force = false)
            }
        }
    }

    // ───────────────────────── Video surface ─────────────────────────

    fun attachView(v: VLCVideoLayout) {
        view = v
        startIfReady()
    }

    fun detachView(v: VLCVideoLayout) {
        if (view !== v) return
        view = null
        player?.detach(v)
    }

    private fun startIfReady() {
        val p = player ?: return
        val v = view ?: return
        p.attach(v)
        if (!opened) {
            opened = true
            open(route.startMs)
        }
    }

    // ───────────────────────── Opening / reconnecting ─────────────────────────

    private fun open(startMs: Long) {
        val p = player ?: return
        val url = try {
            api.buildStreamUrl(route.fileId)
        } catch (e: Exception) {
            status.update { it.copy(error = "Not signed in. Go back and sign in again.") }
            return
        }
        val s = settings.value
        restartedAtMs = startMs
        lastTimeMs = startMs
        ended = false
        pausedAt = null
        reapplyUntil = SystemClock.elapsedRealtime() + REAPPLY_WINDOW_MS
        p.open(url, startMs, s.hardware, s.externalSubtitles.map(Uri::parse))
        AppLog.write("app.log", "open file ${route.fileId} at $startMs ms, hw=${s.hardware}")
    }

    private fun onVlcState(v: VlcState) {
        vlcState.value = v
        if (v.timeMs > 0) {
            lastTimeMs = v.timeMs
            // Playing fine for a while since the last reconnect: reset the budget.
            if (reconnects > 0 && v.timeMs > restartedAtMs + 15_000) reconnects = 0
        }
    }

    private fun onVlcEvent(event: VlcEvent) {
        when (event) {
            VlcEvent.Playing -> {
                pausedAt = null
                audioRouteChanged = false
                status.update { it.copy(reconnecting = false, error = null) }
                reapplyChoices()
            }
            VlcEvent.TracksChanged -> if (SystemClock.elapsedRealtime() < reapplyUntil) reapplyTracks()
            VlcEvent.Paused -> {
                if (pausedAt == null) pausedAt = SystemClock.elapsedRealtime()
                // Saved straight away, so another device sees where it was paused.
                saveProgress(force = true)
            }
            VlcEvent.EndReached -> {
                if (!ended) {
                    ended = true
                    sync.markFinished(route.fileId, player?.lengthMs ?: 0)
                    AppLog.write("app.log", "file ${route.fileId} played to the end")
                }
            }
            VlcEvent.Error -> onError()
        }
    }

    private fun onError() {
        if (cleared) return
        val v = vlcState.value
        // A decoder that can't take the file fails before the first frame: try
        // software once (PLAN.md 5.1) before treating it as a network problem.
        if (!v.started && settings.value.hardware && !triedSoftware) {
            triedSoftware = true
            AppLog.write("app.log", "playback error before start with hardware decoding; retrying file ${route.fileId} in software")
            settings.update { it.copy(hardware = false) }
            open(lastTimeMs)
            return
        }
        if (reconnects < MAX_RECONNECTS) {
            val attempt = ++reconnects
            AppLog.write("app.log", "player error, reconnecting (attempt $attempt/$MAX_RECONNECTS) at $lastTimeMs ms")
            status.update { it.copy(reconnecting = true) }
            reconnectJob?.cancel()
            reconnectJob = viewModelScope.launch {
                delay(attempt * 1000L)
                ensureSession()
                if (!cleared) open(lastTimeMs)
            }
            return
        }
        AppLog.write("app.log", "giving up on file ${route.fileId} after $MAX_RECONNECTS reconnects")
        status.update {
            it.copy(
                reconnecting = false,
                error = "Can't play this file. The codec may not be supported, or the server is unreachable.",
            )
        }
    }

    /** The stream URL carries the login token: if it expired, sign in again so the next URL works. */
    private suspend fun ensureSession() {
        try {
            if (api.me() == null) auth.renew()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.write("app.log", "session check before reconnect failed: ${e.message}")
        }
    }

    private fun reapplyChoices() {
        val p = player ?: return
        val s = settings.value
        if (p.rate != effectiveRate(s)) p.rate = effectiveRate(s)
        if (s.audioDelayMs != 0L) p.setAudioDelay(s.audioDelayMs)
        if (s.subtitleDelayMs != 0L) p.setSubtitleDelay(s.subtitleDelayMs)
        reapplyTracks()
    }

    private fun reapplyTracks() {
        val p = player ?: return
        val v = p.state.value
        chosenAudio?.let { id -> if (v.audioTrack != id && v.audioTracks.any { it.id == id }) p.selectAudio(id) }
        chosenSubtitle?.let { id -> if (v.subtitleTrack != id && v.subtitleTracks.any { it.id == id }) p.selectSubtitle(id) }
    }

    fun retry() {
        reconnects = 0
        status.update { Status() }
        open(lastTimeMs.takeIf { it > 0 } ?: route.startMs)
    }

    /** Reopens where it is with hardware decoding on or off. */
    fun setHardwareDecoding(on: Boolean) {
        if (settings.value.hardware == on) return
        settings.update { it.copy(hardware = on) }
        triedSoftware = !on
        reconnects = 0
        status.update { Status() }
        val at = player?.timeMs?.takeIf { it > 0 } ?: lastTimeMs
        AppLog.write("app.log", "hardware decoding ${if (on) "on" else "off"} for file ${route.fileId}")
        open(at)
    }

    // ───────────────────────── Controls ─────────────────────────

    fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) pause() else play()
    }

    fun play() {
        val p = player ?: return
        if (vlcState.value.ended) {
            open(0)
            return
        }
        // After a long pause (or a change of headphones while paused) the audio
        // device wakes up late and VLC drops ~1.5 s of sound to resync. Seeking to
        // the current position restarts audio and video together cleanly.
        val pausedFor = pausedAt?.let { SystemClock.elapsedRealtime() - it }
        if (pausedFor != null && (pausedFor > LONG_PAUSE_MS || audioRouteChanged)) {
            val at = p.timeMs
            if (at > 0) {
                AppLog.write(
                    "app.log",
                    "resume after ${pausedFor / 1000} s pause" + (if (audioRouteChanged) " (audio output changed)" else "") +
                        ": seeking to $at ms first",
                )
                p.seekTo(at)
            }
        }
        pausedAt = null
        audioRouteChanged = false
        p.play()
    }

    fun pause() {
        player?.pause()
    }

    fun seekTo(ms: Long) {
        val p = player ?: return
        val length = vlcState.value.lengthMs
        val target = if (length > 0) ms.coerceIn(0, (length - 500).coerceAtLeast(0)) else ms.coerceAtLeast(0)
        seekTarget = target
        seekTargetAt = SystemClock.elapsedRealtime()
        if (vlcState.value.ended) {
            open(target)
            return
        }
        p.seekTo(target)
    }

    /** ±10 s etc. Stacks: quick repeated skips count from the previous target. */
    fun skip(deltaMs: Long) {
        val recent = seekTarget?.takeIf { SystemClock.elapsedRealtime() - seekTargetAt < 1_500 }
        seekTo((recent ?: player?.timeMs ?: lastTimeMs) + deltaMs)
    }

    /** Where the picture is (for gesture scrubbing). */
    fun currentTimeMs(): Long = player?.timeMs?.takeIf { it > 0 } ?: lastTimeMs

    fun setRate(rate: Float) {
        settings.update { it.copy(rate = rate) }
        player?.rate = effectiveRate(settings.value)
    }

    /** Long-press: 2x while held. */
    fun setHoldingFast(holding: Boolean) {
        if (settings.value.holdingFast == holding) return
        settings.update { it.copy(holdingFast = holding) }
        player?.rate = effectiveRate(settings.value)
    }

    private fun effectiveRate(s: PlayerSettings) = if (s.holdingFast) 2f else s.rate

    fun setScale(scale: VideoScale) {
        settings.update { it.copy(scale = scale) }
        player?.setScale(scale)
    }

    fun selectAudio(id: Int) {
        chosenAudio = id
        player?.selectAudio(id)
    }

    fun selectSubtitle(id: Int) {
        chosenSubtitle = id
        player?.selectSubtitle(id)
    }

    fun setAudioDelay(ms: Long) {
        settings.update { it.copy(audioDelayMs = ms) }
        player?.setAudioDelay(ms)
    }

    fun setSubtitleDelay(ms: Long) {
        settings.update { it.copy(subtitleDelayMs = ms) }
        player?.setSubtitleDelay(ms)
    }

    /**
     * A subtitle file picked with the system file picker: copied to the app's
     * cache (LibVLC can't read content:// URIs) and loaded. Kept for reconnects.
     */
    fun addSubtitleFile(uri: Uri, onResult: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { copySubtitle(uri) }
                val local = Uri.fromFile(file)
                settings.update { it.copy(externalSubtitles = it.externalSubtitles + local.toString()) }
                player?.addSubtitle(local)
                AppLog.write("app.log", "external subtitles loaded: ${file.name}")
                onResult("Loaded ${file.name.substringAfter('_')}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write("app.log", "loading subtitles failed: $e")
                onResult("Couldn't load that file.")
            }
        }
    }

    private fun copySubtitle(uri: Uri): File {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "subtitles.srt"
        val safe = name.replace(Regex("""[^\w.\- ]"""), "_").take(80)
        val dir = File(context.cacheDir, "subtitles").apply { mkdirs() }
        val target = File(dir, "${route.fileId}_$safe")
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            ?: throw java.io.IOException("can't open $uri")
        return target
    }

    // ───────────────────────── Watch progress ─────────────────────────

    /**
     * Reported every few seconds; ProgressSync applies it locally at once and
     * sends it at most every ~15 s, or straight away when forced (pause, seek,
     * close). Same rules as the Windows PlayerView.SaveProgress.
     */
    private fun saveProgress(force: Boolean) {
        if (ended) return
        val p = player ?: return
        val length = p.lengthMs
        val time = p.timeMs
        if (length <= 0 || time <= 0) return
        // Under 30 s isn't worth a Continue Watching entry - and must not
        // overwrite an older resume point after "Start over".
        if (time < 30_000) return
        // A jump much bigger than one tick of playback is a seek.
        val seeked = lastSavedMs >= 0 && kotlin.math.abs(time - lastSavedMs) > PROGRESS_INTERVAL_MS + 10_000
        lastSavedMs = time
        sync.reportPosition(route.fileId, time, length, force || seeked)
    }

    private fun routeChanged() {
        if (pausedAt != null) audioRouteChanged = true
    }

    override fun onCleared() {
        cleared = true
        saveProgress(force = true)
        reconnectJob?.cancel()
        audioManager.unregisterAudioDeviceCallback(audioDevices)
        player?.release()
        player = null
        view = null
    }

    private companion object {
        const val MAX_RECONNECTS = 3
        const val PROGRESS_INTERVAL_MS = 5_000L
        /** Pauses longer than this resume with a seek (PLAN.md 5.6). */
        const val LONG_PAUSE_MS = 30_000L
        /** After (re)opening, track choices are re-applied as LibVLC reports the tracks. */
        const val REAPPLY_WINDOW_MS = 5_000L
    }
}

/** Speeds offered in the speed sheet. */
val PlaybackRates = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
