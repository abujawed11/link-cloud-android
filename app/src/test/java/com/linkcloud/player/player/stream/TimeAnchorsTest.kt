package com.linkcloud.player.player.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TimeAnchorsTest {
    private val hour = 3_600_000L
    private val fileLength = 1_000_000L

    @Test fun withoutAnchorsBytesMapEvenly() {
        val a = TimeAnchors()
        assertEquals(0.25, a.byteToTime(0.25), 1e-9)
        assertEquals(1.0, a.byteToTime(1.0), 1e-9)
    }

    @Test fun seekGivesAnAnchorAtTheKeyframe() {
        val a = TimeAnchors()
        a.expect(ms = 600_000, newestRequestId = 1, currentMs = 0)
        a.noteTime(590_000, newestRequestId = 2) // keyframe before the target
        a.noteTime(595_000, newestRequestId = 2)
        val line = a.tryAdd(timeMs = 600_500, lengthMs = hour, newest = NewestRequest(2, 200_000), fileLength = fileLength)
        assertNotNull(line)
        val t = 590_000.0 / hour
        assertEquals(t, a.byteToTime(0.2), 1e-9)
        assertEquals(t / 2, a.byteToTime(0.1), 1e-9) // spread evenly before it
        assertEquals(t + (1 - t) / 2, a.byteToTime(0.6), 1e-9) // and after it
    }

    @Test fun noAnchorUntilTheSeekIsReading() {
        val a = TimeAnchors()
        a.expect(ms = 600_000, newestRequestId = 1, currentMs = 0)
        // Same request as before the seek: VLC served it from what it held.
        assertNull(a.tryAdd(600_500, hour, NewestRequest(1, 200_000), fileLength))
        // New request, but playback hasn't reached the target yet.
        assertNull(a.tryAdd(590_000, hour, NewestRequest(2, 200_000), fileLength))
        assertNotNull(a.tryAdd(600_300, hour, NewestRequest(2, 200_000), fileLength))
    }

    @Test fun lateReportsFromBeforeTheSeekAreIgnored() {
        val a = TimeAnchors()
        a.expect(ms = 600_000, newestRequestId = 1, currentMs = 590_000) // a +10 s skip
        a.noteTime(590_400, newestRequestId = 2) // old position, delivered late
        a.tryAdd(600_500, hour, NewestRequest(2, 200_000), fileLength)
        assertEquals(600_000.0 / hour, a.byteToTime(0.2), 1e-9) // used the seek time instead
    }

    @Test fun implausibleAnchorIsDropped() {
        val a = TimeAnchors()
        a.expect(ms = 600_000, newestRequestId = 1, currentMs = 0)
        a.tryAdd(600_500, hour, NewestRequest(2, 900_000), fileLength) // 90 % of bytes at 17 % of time
        assertEquals(0.9, a.byteToTime(0.9), 1e-9)
    }

    @Test fun contradictingAnchorReplacesOldOne() {
        val a = TimeAnchors()
        a.expect(ms = 900_000, newestRequestId = 1, currentMs = 0)
        a.tryAdd(900_500, hour, NewestRequest(2, 300_000), fileLength) // t = 0.25 at b = 0.3
        a.expect(ms = 1_080_000, newestRequestId = 2, currentMs = 900_500)
        a.tryAdd(1_080_500, hour, NewestRequest(3, 280_000), fileLength) // t = 0.3 at b = 0.28: contradicts
        assertEquals(0.3, a.byteToTime(0.28), 1e-9)
        assertEquals(0.3 + (1 - 0.3) * (0.3 - 0.28) / (1 - 0.28), a.byteToTime(0.3), 1e-9)
    }

    @Test fun clearForgetsAnchors() {
        val a = TimeAnchors()
        a.expect(ms = 600_000, newestRequestId = 1, currentMs = 0)
        a.tryAdd(600_500, hour, NewestRequest(2, 200_000), fileLength)
        a.clear()
        assertEquals(0.2, a.byteToTime(0.2), 1e-9)
    }
}
