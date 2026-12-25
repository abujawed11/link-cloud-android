package com.linkcloud.player.player

import android.net.Uri
import androidx.annotation.MainThread
import com.linkcloud.player.core.log.AppLog
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale

/** LibVLC's volume ceiling: 200 % = up to 2x the phone's own maximum. */
const val MAX_VOLUME_PERCENT = 200

/** An audio or subtitle track as LibVLC lists it (id -1 = "Off"). */
data class Track(val id: Int, val name: String)

/** How the picture fills the screen. */
enum class VideoScale(val label: String, val vlc: MediaPlayer.ScaleType) {
    Fit("Fit to screen", MediaPlayer.ScaleType.SURFACE_BEST_FIT),
    Crop("Crop (fill screen)", MediaPlayer.ScaleType.SURFACE_FIT_SCREEN),
    Stretch("Stretch", MediaPlayer.ScaleType.SURFACE_FILL),
    Ratio16x9("16:9", MediaPlayer.ScaleType.SURFACE_16_9),
    Ratio4x3("4:3", MediaPlayer.ScaleType.SURFACE_4_3),
    Original("Original size", MediaPlayer.ScaleType.SURFACE_ORIGINAL),
}

/** What LibVLC reports, as one value the UI can draw from. */
data class VlcState(
    val opening: Boolean = true,
    /** 0-100 while buffering, null otherwise. */
    val bufferingPercent: Float? = null,
    val playing: Boolean = false,
    val ended: Boolean = false,
    /** Reached Playing at least once since the last [VlcPlayer.open]. */
    val started: Boolean = false,
    /** Where the picture is; set at once on open / seek, then from LibVLC's reports. */
    val timeMs: Long = 0,
    /** The last time LibVLC itself reported (-1 = none since open): the stall check and seek-bar anchors use only these. */
    val reportedTimeMs: Long = -1,
    val lengthMs: Long = 0,
    val audioTracks: List<Track> = emptyList(),
    val audioTrack: Int = -1,
    val subtitleTracks: List<Track> = emptyList(),
    val subtitleTrack: Int = -1,
    /** Codec / resolution lines (what the phone is actually decoding). */
    val info: List<String> = emptyList(),
    /** Display size of the picture (pixel aspect applied), 0 until known: the picture-in-picture shape. */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
)

sealed interface VlcEvent {
    data object Error : VlcEvent
    data object EndReached : VlcEvent
    data object Paused : VlcEvent
    data object Playing : VlcEvent
    data object TracksChanged : VlcEvent
}

/**
 * One LibVLC MediaPlayer and its video surface (the player half of the
 * Windows app's PlayerView).
 *
 * All calls on the main thread; LibVLC delivers its events there too. Once
 * [release]d, nothing touches the native player again: a call after release
 * is a native crash, not an exception (PLAN.md 5.6).
 */
@MainThread
class VlcPlayer(private val libVlc: LibVLC) {
    private val player = MediaPlayer(libVlc).apply {
        setEventListener(::onEvent)
        // Size the picture by its own area, not by how the phone is held. Otherwise LibVLC
        // swaps width and height for a wide area on an upright phone (the video's page, the
        // mini player), and the picture is drawn small with black all around it.
        setUseOrientationFromBounds(true)
    }
    private var attachedTo: VLCVideoLayout? = null
    private var released = false

    private val _state = MutableStateFlow(VlcState())
    val state: StateFlow<VlcState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<VlcEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<VlcEvent> = _events.asSharedFlow()

    val isPlaying: Boolean get() = !released && player.isPlaying

    /** Playing, or meant to be and waiting for data (the stall check, PLAN.md 6.6). */
    val isPlayingOrBuffering: Boolean
        get() = !released && player.playerState.let { it == IMedia.State.Playing || it == LIBVLC_BUFFERING }
    val timeMs: Long get() = if (released) 0 else player.time
    val lengthMs: Long get() = if (released) 0 else player.length

    // ───────── Video surface ─────────

    fun attach(view: VLCVideoLayout) {
        if (released || attachedTo === view) return
        if (attachedTo != null) player.detachViews()
        // Attach before play, so LibVLC never has to create a surface of its own.
        player.attachViews(view, null, /* subtitles */ true, /* textureView */ false)
        attachedTo = view
    }

    fun detach(view: VLCVideoLayout) {
        if (released || attachedTo !== view) return
        player.detachViews()
        attachedTo = null
    }

    val hasSurface: Boolean get() = attachedTo != null

    // ───────── Opening ─────────

    /**
     * Opens [url] at [startMs] and plays.
     * @param hardware hardware decoding (LibVLC falls back to software per stream when it can't).
     * External subtitle files are attached once it plays ([addSubtitle]).
     */
    fun open(url: String, startMs: Long, hardware: Boolean) {
        if (released) return
        val media = Media(libVlc, Uri.parse(url)).apply {
            // force = false: LibVLC falls back to software when the hardware decoder can't take the stream.
            setHWDecoderEnabled(hardware, false)
            // Same as Windows: VLC's own buffer stays small; the real buffer is the
            // server connection now, and the prefetch proxy from Phase 3.
            addOption(":network-caching=1000")
            if (startMs > 0) addOption(":start-time=" + String.format(Locale.US, "%.3f", startMs / 1000.0))
        }
        player.media = media
        media.release() // the player holds its own reference
        val old = _state.value // a reopen keeps the length and picture size until LibVLC reports them again
        _state.value = VlcState(
            opening = true,
            timeMs = startMs,
            lengthMs = old.lengthMs,
            videoWidth = old.videoWidth,
            videoHeight = old.videoHeight,
        )
        player.play()
    }

    // ───────── Controls ─────────

    fun play() {
        if (!released) player.play()
    }

    /** Also while buffering (the stall hold pauses a player that is waiting for data). */
    fun pause() {
        if (!released) player.pause()
    }

    fun stop() {
        if (!released) player.stop()
    }

    fun seekTo(ms: Long) {
        if (released) return
        player.setTime(ms.coerceAtLeast(0))
        _state.update { it.copy(timeMs = ms.coerceAtLeast(0), ended = false) }
    }

    var rate: Float
        get() = if (released) 1f else player.rate
        set(value) {
            if (!released) player.rate = value
        }

    fun setScale(scale: VideoScale) {
        if (!released) player.videoScale = scale.vlc
    }

    fun selectAudio(id: Int) {
        if (released) return
        player.setAudioTrack(id)
        refreshTracks()
    }

    fun selectSubtitle(id: Int) {
        if (released) return
        player.setSpuTrack(id)
        refreshTracks()
    }

    /** Loads a subtitle file into what's playing, without showing it: its track appears a moment later. */
    fun addSubtitle(uri: Uri) {
        if (!released) player.addSlave(IMedia.Slave.Type.Subtitle, uri, false)
    }

    /** The subtitle tracks LibVLC lists right now (without "Off"). */
    fun subtitleTrackIds(): Set<Int> {
        refreshTracks()
        return _state.value.subtitleTracks.mapNotNull { t -> t.id.takeIf { it != -1 } }.toSet()
    }

    /** Positive = later (LibVLC takes microseconds). */
    fun setAudioDelay(ms: Long) {
        if (!released) player.setAudioDelay(ms * 1000)
    }

    fun setSubtitleDelay(ms: Long) {
        if (!released) player.setSpuDelay(ms * 1000)
    }

    /**
     * LibVLC's own volume, 0-200 %. Above 100 the Android audio output applies
     * a software gain to the decoded audio: a real boost (loud scenes can clip).
     * Needs an audio output, so it only sticks once playing: re-apply on Playing.
     */
    fun setVolume(percent: Int) {
        if (!released) player.setVolume(percent.coerceIn(0, MAX_VOLUME_PERCENT))
    }

    fun release() {
        if (released) return
        player.setEventListener(null)
        player.stop()
        if (attachedTo != null) player.detachViews()
        attachedTo = null
        player.release()
        released = true
    }

    // ───────── LibVLC events ─────────

    private fun onEvent(event: MediaPlayer.Event) {
        if (released) return
        when (event.type) {
            MediaPlayer.Event.Opening -> _state.update { it.copy(opening = true) }
            MediaPlayer.Event.Buffering -> _state.update {
                it.copy(bufferingPercent = event.buffering.takeIf { b -> b < 100f })
            }
            MediaPlayer.Event.Playing -> {
                _state.update { it.copy(playing = true, opening = false, ended = false, started = true) }
                refreshTracks()
                refreshInfo()
                _events.tryEmit(VlcEvent.Playing)
            }
            MediaPlayer.Event.Paused -> {
                _state.update { it.copy(playing = false) }
                _events.tryEmit(VlcEvent.Paused)
            }
            MediaPlayer.Event.Stopped -> _state.update { it.copy(playing = false) }
            MediaPlayer.Event.EndReached -> {
                _state.update { it.copy(playing = false, ended = true, bufferingPercent = null) }
                _events.tryEmit(VlcEvent.EndReached)
            }
            MediaPlayer.Event.EncounteredError -> {
                _state.update { it.copy(playing = false, opening = false, bufferingPercent = null) }
                _events.tryEmit(VlcEvent.Error)
            }
            MediaPlayer.Event.TimeChanged -> _state.update {
                it.copy(timeMs = event.timeChanged, reportedTimeMs = event.timeChanged, opening = false)
            }
            MediaPlayer.Event.LengthChanged -> _state.update { it.copy(lengthMs = event.lengthChanged) }
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> {
                refreshTracks()
                _events.tryEmit(VlcEvent.TracksChanged)
            }
            MediaPlayer.Event.Vout -> refreshInfo()
        }
    }

    private fun refreshTracks() {
        if (released) return
        _state.update {
            it.copy(
                audioTracks = player.audioTracks?.map { t -> Track(t.id, trackName(t.id, t.name)) }.orEmpty(),
                audioTrack = player.audioTrack,
                subtitleTracks = player.spuTracks?.map { t -> Track(t.id, trackName(t.id, t.name)) }.orEmpty(),
                subtitleTrack = player.spuTrack,
            )
        }
    }

    private fun trackName(id: Int, name: String?): String = if (id == -1) "Off" else name?.takeIf { it.isNotBlank() } ?: "Track $id"

    private fun refreshInfo() {
        val media = player.media ?: return // retained by getMedia(): must be released
        try {
            val tracks = (0 until media.trackCount).mapNotNull { media.getTrack(it) }
            val video = tracks.filterIsInstance<IMedia.VideoTrack>().firstOrNull { it.width > 0 && it.height > 0 }
            val lines = tracks.mapNotNull { t ->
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
            // Anamorphic video: stretch the width by the sample aspect ratio.
            val width = video?.let { v -> if (v.sarNum > 0 && v.sarDen > 0) v.width * v.sarNum / v.sarDen else v.width } ?: 0
            _state.update { it.copy(info = lines, videoWidth = width, videoHeight = video?.height ?: 0) }
        } catch (e: Exception) {
            AppLog.write("app.log", "track info failed: $e")
        } finally {
            media.release()
        }
    }
}

/** libvlc_Buffering: in libvlc's state enum, but not in the Java IMedia.State constants. */
private const val LIBVLC_BUFFERING = 2
