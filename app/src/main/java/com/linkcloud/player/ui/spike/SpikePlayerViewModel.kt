package com.linkcloud.player.ui.spike

// Phase 0 player spike: LibVLC playing the server's stream URL directly (no
// prefetch proxy yet - that is Phase 3). Grows into the real player in Phase 2.

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import com.linkcloud.player.player.PlayerEngine
import com.linkcloud.player.ui.PlayerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import javax.inject.Inject

data class TrackItem(val id: Int, val name: String)

data class PlayerUiState(
    val title: String = "",
    val loading: Boolean = true,
    val bufferingPercent: Float? = null,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val timeMs: Long = 0,
    val lengthMs: Long = 0,
    val error: String? = null,
    val hardwareDecoding: Boolean = true,
    val audioTracks: List<TrackItem> = emptyList(),
    val audioTrack: Int = -1,
    val subtitleTracks: List<TrackItem> = emptyList(),
    val subtitleTrack: Int = -1,
    val rate: Float = 1f,
    val scale: MediaPlayer.ScaleType = MediaPlayer.ScaleType.SURFACE_BEST_FIT,
    /** Codec / resolution lines for the info overlay (what the phone is actually decoding). */
    val info: List<String> = emptyList(),
)

@HiltViewModel
class SpikePlayerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val engine: PlayerEngine,
    private val api: ApiClient,
) : ViewModel() {

    private val route: PlayerRoute = savedStateHandle.toRoute()
    private val _ui = MutableStateFlow(PlayerUiState(title = route.title, hardwareDecoding = route.hw))
    val ui: StateFlow<PlayerUiState> = _ui.asStateFlow()

    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private var layout: VLCVideoLayout? = null
    private var attachedTo: VLCVideoLayout? = null
    private var started = false
    // Set once released: LibVLC objects must never be touched after release
    // (a native crash, not an exception).
    private var released = false

    init {
        viewModelScope.launch {
            try {
                val vlc = engine.get()
                if (released) return@launch
                libVlc = vlc
                player = MediaPlayer(vlc).apply { setEventListener(::onEvent) }
                startIfReady()
            } catch (e: Exception) {
                AppLog.write("app.log", "LibVLC failed to start: $e")
                _ui.update { it.copy(loading = false, error = "Player failed to start: ${e.message}") }
            }
        }
    }

    // ───────── Video surface ─────────

    /** Called when the video view is attached to the window. Playback starts once both the player and the view exist. */
    fun attachView(view: VLCVideoLayout) {
        layout = view
        startIfReady()
    }

    fun detachView(view: VLCVideoLayout) {
        if (layout !== view) return
        layout = null
        if (attachedTo === view && !released) {
            player?.detachViews()
            attachedTo = null
        }
    }

    private fun startIfReady() {
        val p = player ?: return
        val view = layout ?: return
        if (released) return
        if (attachedTo !== view) {
            if (attachedTo != null) p.detachViews()
            // Attach before play, so LibVLC never has to create a surface of its own.
            p.attachViews(view, null, /* subtitles */ true, /* textureView */ false)
            p.videoScale = _ui.value.scale
            attachedTo = view
        }
        if (!started) {
            started = true
            open(route.startMs)
        }
    }

    private fun open(startMs: Long) {
        val p = player ?: return
        val vlc = libVlc ?: return
        val url = try {
            api.buildStreamUrl(route.fileId)
        } catch (e: Exception) {
            _ui.update { it.copy(loading = false, error = "Not signed in. Go back and sign in again.") }
            return
        }
        val hw = _ui.value.hardwareDecoding
        val media = Media(vlc, Uri.parse(url)).apply {
            // force = false: LibVLC falls back to software when the hardware decoder can't take the stream.
            setHWDecoderEnabled(hw, false)
            addOption(":network-caching=1000")
            if (startMs > 0) addOption(":start-time=" + String.format(Locale.US, "%.3f", startMs / 1000.0))
        }
        p.media = media
        media.release() // the player holds its own reference
        p.play()
        _ui.update { it.copy(loading = true, error = null, ended = false, info = emptyList()) }
        AppLog.write("app.log", "open file ${route.fileId} at $startMs ms, hw=$hw")
    }

    // ───────── LibVLC events ─────────

    private fun onEvent(event: MediaPlayer.Event) {
        if (released) return
        when (event.type) {
            MediaPlayer.Event.Opening -> _ui.update { it.copy(loading = true) }
            MediaPlayer.Event.Buffering -> _ui.update {
                it.copy(bufferingPercent = event.buffering.takeIf { b -> b < 100f })
            }
            MediaPlayer.Event.Playing -> {
                _ui.update { it.copy(playing = true, loading = false, error = null, ended = false) }
                refreshTracks()
                refreshInfo()
            }
            MediaPlayer.Event.Paused -> _ui.update { it.copy(playing = false) }
            MediaPlayer.Event.Stopped -> _ui.update { it.copy(playing = false) }
            MediaPlayer.Event.EndReached -> _ui.update { it.copy(playing = false, ended = true) }
            MediaPlayer.Event.EncounteredError -> {
                AppLog.write("app.log", "playback error, file ${route.fileId}, hw=${_ui.value.hardwareDecoding}")
                _ui.update {
                    it.copy(playing = false, loading = false, error = "Can't play this file (playback error).")
                }
            }
            MediaPlayer.Event.TimeChanged -> _ui.update { it.copy(timeMs = event.timeChanged, loading = false) }
            MediaPlayer.Event.LengthChanged -> _ui.update { it.copy(lengthMs = event.lengthChanged) }
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> refreshTracks()
            MediaPlayer.Event.Vout -> refreshInfo()
        }
    }

    private fun refreshTracks() {
        val p = player ?: return
        _ui.update {
            it.copy(
                audioTracks = p.audioTracks?.map { t -> TrackItem(t.id, t.name) }.orEmpty(),
                audioTrack = p.audioTrack,
                subtitleTracks = p.spuTracks?.map { t -> TrackItem(t.id, t.name) }.orEmpty(),
                subtitleTrack = p.spuTrack,
            )
        }
    }

    private fun refreshInfo() {
        val p = player ?: return
        val media = p.media ?: return // retained by getMedia(): must be released
        try {
            val lines = (0 until media.trackCount).mapNotNull { media.getTrack(it) }.mapNotNull { t ->
                val lang = t.language?.let { " [$it]" }.orEmpty()
                when (t) {
                    is IMedia.VideoTrack -> {
                        val fps = if (t.frameRateDen > 0) String.format(Locale.US, " %.2f fps", t.frameRateNum.toDouble() / t.frameRateDen) else ""
                        "Video: ${t.codec} ${t.width}x${t.height}$fps"
                    }
                    is IMedia.AudioTrack -> "Audio: ${t.codec} ${t.channels}ch ${t.rate} Hz$lang"
                    is IMedia.SubtitleTrack -> "Subtitle: ${t.codec}$lang"
                    else -> null
                }
            }
            _ui.update { it.copy(info = lines + "Decoding: ${if (it.hardwareDecoding) "hardware (if supported)" else "software"}") }
        } catch (e: Exception) {
            AppLog.write("app.log", "track info failed: $e")
        } finally {
            media.release()
        }
    }

    // ───────── Controls ─────────

    fun togglePlay() {
        val p = player ?: return
        when {
            _ui.value.ended -> open(0)
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    fun pause() {
        val p = player ?: return
        if (!released && p.isPlaying) p.pause()
    }

    fun seekTo(ms: Long) {
        val p = player ?: return
        val length = _ui.value.lengthMs
        val target = if (length > 0) ms.coerceIn(0, (length - 500).coerceAtLeast(0)) else ms.coerceAtLeast(0)
        p.setTime(target)
        _ui.update { it.copy(timeMs = target) }
    }

    fun skip(deltaMs: Long) = seekTo(_ui.value.timeMs + deltaMs)

    fun selectAudio(id: Int) {
        player?.setAudioTrack(id)
        refreshTracks()
    }

    fun selectSubtitle(id: Int) {
        player?.setSpuTrack(id)
        refreshTracks()
    }

    fun cycleRate() {
        val rates = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
        val next = rates[(rates.indexOf(_ui.value.rate).coerceAtLeast(0) + 1) % rates.size]
        player?.rate = next
        _ui.update { it.copy(rate = next) }
    }

    fun cycleScale() {
        val scales = listOf(
            MediaPlayer.ScaleType.SURFACE_BEST_FIT,
            MediaPlayer.ScaleType.SURFACE_FILL,
            MediaPlayer.ScaleType.SURFACE_16_9,
            MediaPlayer.ScaleType.SURFACE_4_3,
            MediaPlayer.ScaleType.SURFACE_ORIGINAL,
        )
        val next = scales[(scales.indexOf(_ui.value.scale).coerceAtLeast(0) + 1) % scales.size]
        player?.videoScale = next
        _ui.update { it.copy(scale = next) }
    }

    /** Test switch: reopen at the current position with hardware decoding on/off. */
    fun toggleHardwareDecoding() {
        val at = _ui.value.timeMs
        _ui.update { it.copy(hardwareDecoding = !it.hardwareDecoding) }
        player?.stop()
        open(at)
    }

    fun retry() = open(_ui.value.timeMs.takeIf { it > 0 } ?: route.startMs)

    override fun onCleared() {
        released = true
        player?.let { p ->
            p.setEventListener(null)
            p.stop()
            if (attachedTo != null) p.detachViews()
            p.release()
        }
        player = null
        attachedTo = null
        layout = null
    }
}
