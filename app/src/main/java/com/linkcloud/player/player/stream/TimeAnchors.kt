package com.linkcloud.player.player.stream

import java.util.Locale
import kotlin.math.abs

/**
 * Maps the proxy's cached byte ranges onto the seek bar, which is in time
 * (port of the Windows PlayerControlsWindow's time anchors).
 *
 * Videos don't have an even bitrate: dividing by the file size draws the
 * ranges minutes away from the playhead. So bytes are mapped to time through
 * known (byte, time) pairs, both as 0-1 fractions, sorted by byte. After each
 * seek, VLC's new request starts at the byte of the keyframe before the seek
 * target, which gives an exact pair. In between, bytes are spread evenly.
 *
 * Main thread only.
 */
class TimeAnchors {
    private val anchors = ArrayList<Pair<Double, Double>>() // (byte, time), sorted by byte

    private var seekMs: Long? = null      // seek waiting for its request to show up
    private var requestId = 0             // proxy request id when that seek was made
    private var keyframeMs: Long? = null  // earliest time VLC reported since that seek's request opened
    private var oldMs = 0L                // playback time just before the seek

    fun clear() {
        anchors.clear()
        seekMs = null
    }

    /** A seek to [ms] is starting (called before it's applied); its request will give an anchor. */
    fun expect(ms: Long, newestRequestId: Int, currentMs: Long) {
        seekMs = ms
        requestId = newestRequestId
        keyframeMs = null
        oldMs = currentMs
    }

    /**
     * Every time VLC reports a time. VLC can only start decoding at the
     * keyframe before the seek target, and that keyframe is where its new
     * request starts; the lowest time reported after that request opened is
     * the keyframe's time, the right partner for the request's first byte.
     */
    fun noteTime(ms: Long, newestRequestId: Int) {
        val seek = seekMs ?: return
        if (newestRequestId == requestId) return // seek not reading yet
        if (ms > seek || ms < seek - MAX_KEYFRAME_GAP_MS) return
        // A report from before the seek, delivered late (a +10 s skip puts the
        // old position inside the window above).
        if (abs(ms - oldMs) < 1_500) return
        val known = keyframeMs
        if (known == null || ms < known) keyframeMs = ms
    }

    /**
     * Every half second. Once VLC is playing from the seek target, the newest
     * request is the one it opened for that spot. (Before that, VLC may still
     * be reading the file's header or index.) A seek inside what VLC already
     * holds makes no new request and gives no anchor.
     *
     * @return a line for stream.log when an anchor was taken, else null.
     */
    fun tryAdd(timeMs: Long, lengthMs: Long, newest: NewestRequest, fileLength: Long): String? {
        val seek = seekMs ?: return null
        if (lengthMs <= 0 || fileLength <= 0) return null
        if (newest.id == requestId) return null
        if (timeMs < seek + 200) return null // not playing from there yet
        seekMs = null
        if (timeMs > seek + 20_000) return null // too long ago to be sure which request it was

        // The keyframe's time when VLC reported it, otherwise the seek target
        // (off by at most one keyframe gap).
        val anchorMs = keyframeMs ?: seek
        val line = "seek bar anchor: seek to ${seconds(seek)}s, keyframe at " +
            (keyframeMs?.let { "${seconds(it)}s" } ?: "unknown (using seek time)") + ", byte ${newest.start}"
        val b = newest.start.toDouble() / fileLength
        val t = anchorMs.toDouble() / lengthMs
        // Sanity check: bitrate varies, but not by this much over a whole file.
        if (t <= 0 || t >= 1 || b <= 0 || abs(b - t) > 0.15) return line
        // Drop old anchors this one contradicts (and near-duplicates), keeping the map increasing.
        anchors.removeAll { (ab, at) -> abs(at - t) < 0.001 || (at < t) != (ab < b) }
        anchors += b to t
        anchors.sortBy { it.first }
        return line
    }

    /** A byte position (0-1 of the file) as a position on the seek bar (0-1 of the duration). */
    fun byteToTime(b: Double): Double {
        var prevByte = 0.0
        var prevTime = 0.0
        for ((anchorByte, anchorTime) in anchors) {
            if (b <= anchorByte) return lerp(prevByte, prevTime, anchorByte, anchorTime, b)
            prevByte = anchorByte
            prevTime = anchorTime
        }
        return lerp(prevByte, prevTime, 1.0, 1.0, b)
    }

    private fun lerp(b0: Double, t0: Double, b1: Double, t1: Double, b: Double): Double =
        if (b1 <= b0) t1 else (t0 + (b - b0) * (t1 - t0) / (b1 - b0)).coerceIn(0.0, 1.0)

    private fun seconds(ms: Long) = String.format(Locale.US, "%.1f", ms / 1000.0)

    private companion object {
        // VLC restarts decoding at the keyframe before the seek target; no
        // sensible encode puts keyframes further apart than this.
        const val MAX_KEYFRAME_GAP_MS = 15_000L
    }
}
