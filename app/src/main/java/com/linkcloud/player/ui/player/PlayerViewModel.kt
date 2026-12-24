package com.linkcloud.player.ui.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.data.auth.AuthRepository
import com.linkcloud.player.data.download.DownloadRepository
import com.linkcloud.player.data.library.LibraryRepository
import com.linkcloud.player.data.progress.ProgressSync
import com.linkcloud.player.data.subtitles.SubtitleSync
import com.linkcloud.player.player.MAX_VOLUME_PERCENT
import com.linkcloud.player.player.MediaIntegration
import com.linkcloud.player.player.PlayerEngine
import com.linkcloud.player.player.StoryboardPreview
import com.linkcloud.player.player.VideoScale
import com.linkcloud.player.player.VlcEvent
import com.linkcloud.player.player.VlcPlayer
import com.linkcloud.player.player.VlcState
import com.linkcloud.player.player.stream.StreamCacheFactory
import com.linkcloud.player.player.stream.StreamCacheProxy
import com.linkcloud.player.player.stream.StreamNetworkState
import com.linkcloud.player.player.stream.TimeAnchors
import com.linkcloud.player.ui.PlayerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs

/** Choices the user made in the player (kept across reconnects). */
data class PlayerSettings(
    val hardware: Boolean = true,
    val rate: Float = 1f,
    /** Temporary 2x while a long-press is held. */
    val holdingFast: Boolean = false,
    val scale: VideoScale = VideoScale.Fit,
    val audioDelayMs: Long = 0,
    val subtitleDelayMs: Long = 0,
    /**
     * LibVLC volume, 100-200 %: the boost above the phone's maximum. Starts at
     * 100 for every video (a new player screen = a new ViewModel).
     */
    val volumePercent: Int = 100,
    /** Videos open in full screen instead of on their page (remembered for every video). */
    val alwaysFullscreen: Boolean = false,
)

/** What the prefetch proxy adds to the screen (PLAN.md 6.6). */
data class StreamUi(
    /** Downloaded ranges, as fractions (0-1) of the duration, for the seek bar. */
    val cached: List<ClosedFloatingPointRange<Float>> = emptyList(),
    /** "Buffering… 4.5 MB/s" / "Connection lost - reconnecting…" while playback waits for the network. */
    val netText: String? = null,
    /** Paused by the stall hold (not by the user): shown as playing. */
    val holding: Boolean = false,
)

data class PlayerUi(
    val title: String,
    val vlc: VlcState = VlcState(),
    val settings: PlayerSettings = PlayerSettings(),
    val stream: StreamUi = StreamUi(),
    /** The subtitle menu; the one that is on is [VlcState.subtitleTrack]. */
    val subtitles: List<SubtitleOption> = emptyList(),
    /** "Connection lost - reconnecting…" (attempt n). */
    val reconnecting: Boolean = false,
    val error: String? = null,
    /** Shown on the error screen while hardware decoding is on. */
    val canTrySoftware: Boolean = false,
) {
    val loading: Boolean get() = error == null && (vlc.opening || reconnecting)
    val buffering: Float? get() = if (error == null && !vlc.opening) vlc.bufferingPercent else null

    /** Playing, or held by the stall hold (which resumes by itself). */
    val playingOrHeld: Boolean get() = vlc.playing || stream.holding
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
    private val streamCache: StreamCacheFactory,
    private val library: LibraryRepository,
    subtitleSync: SubtitleSync,
    private val downloads: DownloadRepository,
) : ViewModel() {

    private val route: PlayerRoute = savedStateHandle.toRoute()
    val fileId: Int get() = route.fileId

    /** Pictures over the seek bar while dragging (PLAN.md Phase 5). */
    val storyboard = StoryboardPreview(api, auth, route.fileId, viewModelScope)

    private val subtitles = SubtitleController(context, viewModelScope, route.fileId, subtitleSync)

    private val vlcState = MutableStateFlow(VlcState())
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    // Read at once: the screen's first layout depends on it.
    private val settings = MutableStateFlow(PlayerSettings(alwaysFullscreen = prefs.getBoolean(KEY_FULLSCREEN, false)))
    private val status = MutableStateFlow(Status())
    private val stream = MutableStateFlow(StreamUi())

    private data class Status(val reconnecting: Boolean = false, val error: String? = null)

    val ui: StateFlow<PlayerUi> = combine(vlcState, settings, status, stream, subtitles.external) { v, s, st, sm, external ->
        PlayerUi(
            title = route.title,
            vlc = v,
            settings = s,
            stream = sm,
            subtitles = subtitleOptions(v.subtitleTracks, external),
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

    // The user's audio choice, re-applied after a reconnect (subtitles: SubtitleController).
    private var chosenAudio: Int? = null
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
    // Quick skips in a row: one seek to the final target (SKIP_COALESCE_MS).
    private var skipJob: Job? = null
    private var lastSkipAt = 0L

    /** The downloaded copy, played instead of the stream when there is one. */
    private var localFile: File? = null

    // ── Prefetch proxy (PLAN.md 6); null = streaming the server URL directly ──
    private var proxy: StreamCacheProxy? = null
    private var networkWatch: AutoCloseable? = null
    private var bufferJob: Job? = null
    private val anchors = TimeAnchors()
    private var lastDownloaded = 0L
    private var lastSpeedSample = SystemClock.elapsedRealtime()
    private var speedBps = 0.0

    // ── Stall hold (port of the Windows UpdateBuffered / ResumeAfterStall) ──
    // While VLC is starved of data its clock keeps running, so when data
    // returns every frame is "late" and the decoder drops reference frames to
    // catch up: seconds of smeared, over-bright picture. So a real stall
    // pauses playback, and once data flows again it seeks back to where the
    // picture froze: a seek restarts decoding cleanly from a keyframe.
    private var revealed = false            // LibVLC has reported a time at least once
    private var stallHold = false           // paused by us because of a stall (not by the user)
    private var resyncAtMs: Long? = null    // seek here before playing on after a stall
    private var dataFlowingSince: Long? = null
    private var lastSeenTime = -1L
    private var lastTimeAdvance = SystemClock.elapsedRealtime()
    private var pendingSeekMs: Long? = null // target of the last seek, until playback gets there
    private var pendingSeekAt = 0L

    // ── Headset buttons, audio focus, unplugged headphones (PLAN.md 5.7) ──
    private var media: MediaIntegration? = null
    private var resumeOnFocusGain = false   // paused by a short interruption (a call): resume after it
    private var publishedPlaying: Boolean? = null
    private var publishedRate = 1f
    private var publishedLength = -1L
    private var artwork: android.graphics.Bitmap? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audioDevices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = routeChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = routeChanged()
    }

    init {
        audioManager.registerAudioDeviceCallback(audioDevices, Handler(Looper.getMainLooper()))
        media = MediaIntegration(context, mediaListener())
        loadArtwork()
        storyboard.load()
        viewModelScope.launch {
            try {
                val vlc = engine.get()
                if (cleared) return@launch
                val p = VlcPlayer(vlc)
                player = p
                subtitles.player = p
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
            viewModelScope.launch {
                localFile = downloads.localFile(route.fileId)
                if (localFile == null) startStreamCache()
                if (!cleared) open(route.startMs)
            }
        }
    }

    /** Starts the prefetch proxy; without it (it couldn't start) the server URL is played directly. */
    private suspend fun startStreamCache() {
        val origin = try {
            api.buildStreamUrl(route.fileId)
        } catch (e: Exception) {
            return // open() reports it
        }
        val started = streamCache.start(origin) { renewStreamUrl() } ?: return
        if (cleared) {
            started.close()
            return
        }
        proxy = started
        networkWatch = streamCache.watchNetwork { started.setReadAheadLimit(it) }
        bufferJob = viewModelScope.launch {
            while (true) {
                delay(BUFFER_TICK_MS)
                updateBuffered()
            }
        }
    }

    /**
     * For the proxy, when the server rejects the stream URL's login token
     * mid-playback (on the proxy's thread): signs in again with the saved login
     * if the session really expired. Null = can't.
     */
    private suspend fun renewStreamUrl(): String? = try {
        if (api.me() != null || auth.renew()) api.buildStreamUrl(route.fileId) else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.write("stream.log", "session renew failed: ${e.message}")
        null
    }

    /** The proxy gave up (or the player is closing): stream directly from now on. */
    private fun dropProxy() {
        bufferJob?.cancel()
        bufferJob = null
        networkWatch?.close()
        networkWatch = null
        proxy?.close()
        proxy = null
        anchors.clear()
        stallHold = false
        resyncAtMs = null
        stream.value = StreamUi()
    }

    // ───────────────────────── Opening / reconnecting ─────────────────────────

    private fun open(startMs: Long) {
        val p = player ?: return
        if (proxy?.isFailed == true) {
            AppLog.write("stream.log", "stream cache failed, switching to direct streaming")
            dropProxy()
        }
        val local = localFile?.takeIf { it.isFile } // deleted meanwhile: stream it
        val url = local?.let { Uri.fromFile(it).toString() } ?: proxy?.url ?: try {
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
        // Like the Windows OnPlaybackRestarting: a reopen resets the stall hold,
        // and its first request gives the seek bar a time anchor.
        stallHold = false
        resyncAtMs = null
        dataFlowingSince = null
        pendingSeekMs = startMs
        pendingSeekAt = SystemClock.elapsedRealtime() + 10_000 // hold it while it reconnects
        proxy?.let { if (startMs > 0) anchors.expect(startMs, it.newestRequest.id, p.timeMs) }
        stream.update { it.copy(holding = false, netText = null) }
        subtitles.onRestarting()
        p.open(url, startMs, s.hardware)
        AppLog.write("app.log", "open file ${route.fileId} at $startMs ms, hw=${s.hardware}" + if (local != null) ", downloaded copy" else "")
    }

    private fun onVlcState(v: VlcState) {
        vlcState.value = v
        val reported = v.reportedTimeMs
        if (reported >= 0 && reported != lastSeenTime) {
            revealed = true
            lastSeenTime = reported
            lastTimeAdvance = SystemClock.elapsedRealtime()
            proxy?.let { anchors.noteTime(reported, it.newestRequest.id) }
            pendingSeekMs?.let { target ->
                // Playback has got to the seek target (or it's been a while).
                if (abs(reported - target) < 2_000 || SystemClock.elapsedRealtime() - pendingSeekAt > 4_000) pendingSeekMs = null
            }
        }
        publishPlayback(v)
        if (v.timeMs > 0) {
            lastTimeMs = v.timeMs
            // Playing fine for a while since the last reconnect: reset the budget.
            if (reconnects > 0 && v.timeMs > restartedAtMs + 15_000) reconnects = 0
        }
    }

    private fun onVlcEvent(event: VlcEvent) {
        when (event) {
            VlcEvent.Playing -> {
                // A call going on (focus refused): don't play over it.
                if (media?.requestFocus() == false) {
                    pause()
                    return
                }
                pausedAt = null
                audioRouteChanged = false
                status.update { it.copy(reconnecting = false, error = null) }
                reapplyChoices()
            }
            VlcEvent.TracksChanged -> {
                subtitles.onTracksChanged()
                if (SystemClock.elapsedRealtime() < reapplyUntil) reapplyTracks()
            }
            VlcEvent.Paused -> {
                if (stallHold) return // held for the network, not paused by the user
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
        // (Not when the proxy gave up: that error is the network's, not the decoder's.)
        if (!v.started && settings.value.hardware && !triedSoftware && proxy?.isFailed != true) {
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
        if (s.volumePercent != 100) p.setVolume(s.volumePercent) // a new audio output starts at 100
        reapplyTracks()
        subtitles.onPlaying()
    }

    private fun reapplyTracks() {
        val p = player ?: return
        val v = p.state.value
        chosenAudio?.let { id -> if (v.audioTrack != id && v.audioTracks.any { it.id == id }) p.selectAudio(id) }
        subtitles.chosenEmbedded?.let { id -> if (v.subtitleTrack != id && v.subtitleTracks.any { it.id == id }) p.selectSubtitle(id) }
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
        if (stallHold || p.isPlaying) pause() else play()
    }

    fun play() {
        val p = player ?: return
        resumeOnFocusGain = false
        if (vlcState.value.ended) {
            open(0)
            return
        }
        // After a long pause (or a change of headphones while paused) the audio
        // device wakes up late and VLC drops ~1.5 s of sound to resync. Seeking to
        // the current position restarts audio and video together cleanly.
        val pausedFor = pausedAt?.let { SystemClock.elapsedRealtime() - it }
        val resync = resyncAtMs
        if (resync != null) {
            // Paused by the user during a stall hold: resume where the picture froze.
            resyncAtMs = null
            seekInternal(resync)
        } else if (pausedFor != null && (pausedFor > LONG_PAUSE_MS || audioRouteChanged)) {
            val at = p.timeMs
            if (at > 0) {
                AppLog.write(
                    "app.log",
                    "resume after ${pausedFor / 1000} s pause" + (if (audioRouteChanged) " (audio output changed)" else "") +
                        ": seeking to $at ms first",
                )
                seekInternal(at)
            }
        }
        pausedAt = null
        audioRouteChanged = false
        p.play()
    }

    fun pause() {
        val p = player ?: return
        resumeOnFocusGain = false
        if (stallHold) {
            // Paused while held for the network: becomes an ordinary pause by
            // the user (no auto-resume). The next play still resyncs.
            stallHold = false
            pausedAt = SystemClock.elapsedRealtime()
            stream.update { it.copy(holding = false) }
            saveProgress(force = true)
            publishPlayback(vlcState.value)
        }
        p.pause()
    }

    fun seekTo(ms: Long) {
        skipJob?.cancel() // a seek of its own replaces a skip still waiting
        skipJob = null
        seekNow(ms)
    }

    private fun clampSeek(ms: Long): Long {
        val length = vlcState.value.lengthMs
        return if (length > 0) ms.coerceIn(0, (length - 500).coerceAtLeast(0)) else ms.coerceAtLeast(0)
    }

    private fun seekNow(ms: Long) {
        player ?: return
        val target = clampSeek(ms)
        seekTarget = target
        seekTargetAt = SystemClock.elapsedRealtime()
        resyncAtMs = null // the user's seek restarts decoding anyway
        if (vlcState.value.ended) {
            open(target)
            return
        }
        seekInternal(target)
    }

    private fun seekInternal(target: Long) {
        val p = player ?: return
        pendingSeekMs = target
        pendingSeekAt = SystemClock.elapsedRealtime()
        proxy?.let { anchors.expect(target, it.newestRequest.id, p.timeMs) }
        p.seekTo(target)
        publishedPlaying = null // the session's position jumped: report it again
    }

    // ───────────────────────── Media session / audio focus ─────────────────────────

    private fun mediaListener() = object : MediaIntegration.Listener {
        override fun onPlayRequested() = play()
        override fun onPauseRequested() = pause()
        override fun onSeekRequested(ms: Long) = seekTo(ms)
        override fun onSkipRequested(deltaMs: Long) = skip(deltaMs)

        override fun onFocusLost(transient: Boolean) {
            val p = player ?: return
            if (!p.isPlaying && !stallHold) return
            AppLog.write("app.log", "audio focus lost${if (transient) " for a moment" else ""}: pausing")
            pause()
            resumeOnFocusGain = transient
        }

        override fun onFocusRegained() {
            if (!resumeOnFocusGain) return
            resumeOnFocusGain = false
            AppLog.write("app.log", "audio focus back: resuming")
            play()
        }

        override fun onBecomingNoisy() {
            val p = player ?: return
            if (!p.isPlaying && !stallHold) return
            AppLog.write("app.log", "headphones disconnected: pausing")
            pause()
        }
    }

    /** Tells the media session (headset buttons, car / Bluetooth displays) what's playing. */
    private fun publishPlayback(v: VlcState) {
        val m = media ?: return
        val playing = v.playing || stallHold
        val rate = player?.rate ?: 1f
        if (playing != publishedPlaying || rate != publishedRate) {
            publishedPlaying = playing
            publishedRate = rate
            m.setPlayback(playing, v.timeMs, rate)
        }
        if (v.lengthMs > 0 && v.lengthMs != publishedLength) {
            publishedLength = v.lengthMs
            m.setMetadata(route.title, v.lengthMs, artwork)
        }
    }

    /** The library thumbnail, for the media session. */
    private fun loadArtwork() {
        val url = library.find(route.fileId)?.thumbnailUrl ?: return
        viewModelScope.launch {
            try {
                val request = ImageRequest.Builder(context).data(url).allowHardware(false).build()
                val bitmap = SingletonImageLoader.get(context).execute(request).image?.toBitmap() ?: return@launch
                artwork = bitmap
                if (publishedLength > 0) media?.setMetadata(route.title, publishedLength, bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.write("app.log", "thumbnail for the media session failed: ${e.message}")
            }
        }
    }

    // ───────────────────────── Prefetch: seek-bar ranges, speed, stall hold ─────────────────────────

    /**
     * Every 500 ms while the proxy is in use: cached ranges for the seek bar,
     * the download speed, and a "Buffering" / "Reconnecting" indicator (plus
     * the stall hold) when the video is stuck waiting for the network.
     */
    private fun updateBuffered() {
        val px = proxy ?: return
        val p = player ?: return
        val now = SystemClock.elapsedRealtime()

        anchors.tryAdd(p.timeMs, p.lengthMs, px.newestRequest, px.length)?.let { AppLog.write("stream.log", it) }
        val cached = px.cachedRanges().map {
            anchors.byteToTime(it.start).toFloat()..anchors.byteToTime(it.end).toFloat()
        }

        val downloadedNow = px.bytesDownloaded
        val dt = (now - lastSpeedSample) / 1000.0
        if (dt > 0) {
            val instant = (downloadedNow - lastDownloaded) / dt
            speedBps = if (speedBps <= 0) instant else speedBps * 0.7 + instant * 0.3
        }
        lastDownloaded = downloadedNow
        lastSpeedSample = now

        // VLC keeps ~1 s decoded, so a short wait on the network is invisible;
        // only react once playback itself has stopped moving.
        val stall = px.currentStallMs
        val stuck = revealed && p.isPlayingOrBuffering && stall != null && stall > 1_500 && now - lastTimeAdvance > 1_000

        if (stuck && !stallHold) {
            // Playback has run dry: hold it (VLC applies the pause as soon as
            // its blocked read returns) and remember where it froze. Nothing
            // played yet (a cold start that stalls): resync to where it was
            // opened, not 0, which would lose the resume point.
            stallHold = true
            resyncAtMs = pendingSeekMs ?: (if (lastSeenTime > 0) lastSeenTime else route.startMs)
            dataFlowingSince = null
            p.pause()
            AppLog.write("stream.log", "playback stalled at $resyncAtMs ms - holding until data flows again")
        }
        if (stallHold) {
            // Resume once the stream has been delivering again for a moment, so
            // there's a small cushion rather than another stall a second later.
            if (px.currentStallMs == null) {
                val since = dataFlowingSince ?: now.also { dataFlowingSince = it }
                if (now - since >= STALL_RESUME_CUSHION_MS) resumeAfterStall()
            } else {
                dataFlowingSince = null
            }
        }

        val netText = if (stuck || stallHold) {
            if (px.networkState == StreamNetworkState.Reconnecting) "Connection lost - reconnecting…"
            else "Buffering…  ${formatSpeed(speedBps)}"
        } else {
            null
        }
        stream.value = StreamUi(cached, netText, stallHold)
    }

    private fun resumeAfterStall() {
        val p = player ?: return
        stallHold = false
        // The picture was frozen on purpose; don't count that as a new stall.
        lastTimeAdvance = SystemClock.elapsedRealtime()
        resyncAtMs?.let {
            resyncAtMs = null
            seekInternal(it)
        }
        p.play()
        AppLog.write("stream.log", "data flowing again - resuming playback")
    }

    private fun formatSpeed(bytesPerSecond: Double): String =
        if (bytesPerSecond >= 1024 * 1024) String.format(Locale.US, "%.1f MB/s", bytesPerSecond / (1024 * 1024))
        else String.format(Locale.US, "%.0f KB/s", bytesPerSecond / 1024)

    /**
     * ±10 s etc. Stacks: quick repeated skips count from the previous target.
     * The first skip seeks at once; one that follows within SKIP_COALESCE_MS
     * only moves the target, and a single seek goes out once the taps stop.
     */
    fun skip(deltaMs: Long) {
        player ?: return
        val now = SystemClock.elapsedRealtime()
        val recent = seekTarget?.takeIf { now - seekTargetAt < 1_500 }
        val target = clampSeek((recent ?: player?.timeMs ?: lastTimeMs) + deltaMs)
        val quick = now - lastSkipAt < SKIP_COALESCE_MS
        lastSkipAt = now
        skipJob?.cancel()
        skipJob = null
        if (!quick) {
            seekNow(target)
            return
        }
        // Remember the target so the next tap stacks on it, seek a bit later.
        seekTarget = target
        seekTargetAt = now
        skipJob = viewModelScope.launch {
            delay(SKIP_COALESCE_MS)
            skipJob = null
            seekNow(target)
        }
    }

    /** Where the picture is (for gesture scrubbing). */
    fun currentTimeMs(): Long = player?.timeMs?.takeIf { it > 0 } ?: lastTimeMs

    fun setRate(rate: Float) {
        settings.update { it.copy(rate = rate) }
        player?.rate = effectiveRate(settings.value)
        publishPlayback(vlcState.value)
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

    fun selectSubtitle(id: Int) = subtitles.select(id)

    fun setAudioDelay(ms: Long) {
        settings.update { it.copy(audioDelayMs = ms) }
        player?.setAudioDelay(ms)
    }

    fun setSubtitleDelay(ms: Long) {
        settings.update { it.copy(subtitleDelayMs = ms) }
        player?.setSubtitleDelay(ms)
    }

    val alwaysFullscreen: Boolean get() = settings.value.alwaysFullscreen

    fun setAlwaysFullscreen(on: Boolean) {
        settings.update { it.copy(alwaysFullscreen = on) }
        prefs.edit().putBoolean(KEY_FULLSCREEN, on).apply()
    }

    /** The current boost, read straight from the settings (ui lags a frame behind). */
    val volumeBoost: Int get() = settings.value.volumePercent

    /** Volume boost above the phone's maximum: 100 (none) to 200 %. */
    fun setVolumeBoost(percent: Int) {
        val value = percent.coerceIn(100, MAX_VOLUME_PERCENT)
        if (value == settings.value.volumePercent) return
        settings.update { it.copy(volumePercent = value) }
        player?.setVolume(value)
    }

    /** Subtitles: a file picked with the system file picker. [onResult] gets a message for the user. */
    fun addSubtitleFile(uri: Uri, onResult: (String) -> Unit) = subtitles.addFile(uri, onResult)

    /** Removes an external subtitle file, on every device. */
    fun removeSubtitle(trackId: Int) = subtitles.remove(trackId)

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
        subtitles.close()
        audioManager.unregisterAudioDeviceCallback(audioDevices)
        player?.release()
        player = null
        view = null
        dropProxy() // returns at once; the cache folder is deleted in the background
        media?.close()
        media = null
    }

    private companion object {
        const val KEY_FULLSCREEN = "player_always_fullscreen"
        const val MAX_RECONNECTS = 3
        const val PROGRESS_INTERVAL_MS = 5_000L
        /** Pauses longer than this resume with a seek (PLAN.md 5.6). */
        const val LONG_PAUSE_MS = 30_000L
        /** After (re)opening, track choices are re-applied as LibVLC reports the tracks. */
        const val REAPPLY_WINDOW_MS = 5_000L
        const val BUFFER_TICK_MS = 500L
        /** Data must flow this long before a stall hold resumes. */
        const val STALL_RESUME_CUSHION_MS = 2_000L
        /**
         * Skips this close together become one seek, sent this long after the
         * last one: every seek flushes VLC's buffer, so +10 +10 +10 as three
         * seeks stutters where one +30 doesn't.
         */
        const val SKIP_COALESCE_MS = 250L
    }
}

/** Speeds offered in the speed sheet. */
val PlaybackRates = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
