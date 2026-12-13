package com.linkcloud.player.data.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StateRulesTest {

    @Test fun progressSetsResumePointAndTimes() {
        val s = LocalState()
        StateRules.applyProgress(s, positionMs = 60_000, durationMs = 3_600_000, at = 1_000, lastWatchedAt = null)
        assertEquals(60_000, s.positionMs)
        assertEquals(3_600_000, s.durationMs)
        assertEquals(1_000L, s.lastWatchedAt)
        assertEquals(1_000L, s.progressUpdatedAt)
        assertFalse(s.watched)
    }

    @Test fun pastNinetyFivePercentIsWatchedAndClearsResumePoint() {
        val s = LocalState(positionMs = 100_000)
        StateRules.applyProgress(s, positionMs = 3_420_000, durationMs = 3_600_000, at = 2_000, lastWatchedAt = null)
        assertTrue(s.watched)
        assertEquals(0, s.positionMs)
    }

    @Test fun clearingProgressKeepsLastWatched() {
        val s = LocalState(positionMs = 100_000, lastWatchedAt = 500)
        StateRules.applyProgress(s, 0, 0, at = 2_000, lastWatchedAt = null)
        assertEquals(0, s.positionMs)
        assertEquals(500L, s.lastWatchedAt) // position 0 doesn't touch it
        assertEquals(2_000L, s.progressUpdatedAt)
    }

    @Test fun watchedClearsResumePoint() {
        val s = LocalState(positionMs = 100_000, progressUpdatedAt = 5_000)
        StateRules.applyWatched(s, watched = true, at = 3_000)
        assertTrue(s.watched)
        assertEquals(0, s.positionMs)
        assertEquals(5_000L, s.progressUpdatedAt) // never moves back
        assertEquals(3_000L, s.lastWatchedAt)
    }

    @Test fun pendingNewerProgressWinsOverServer() {
        val server = LocalState(positionMs = 60_000, durationMs = 3_600_000, progressUpdatedAt = 1_000)
        StateRules.applyPending(server, PendingChange(hasProgress = true, positionMs = 90_000, durationMs = 3_600_000, progressAt = 2_000))
        assertEquals(90_000, server.positionMs)
    }

    @Test fun pendingOlderProgressLosesToServer() {
        val server = LocalState(positionMs = 60_000, durationMs = 3_600_000, progressUpdatedAt = 5_000)
        StateRules.applyPending(server, PendingChange(hasProgress = true, positionMs = 90_000, durationMs = 3_600_000, progressAt = 2_000))
        assertEquals(60_000, server.positionMs)
    }

    @Test fun pendingFlagsApplied() {
        val s = LocalState()
        StateRules.applyPending(s, PendingChange(favorite = true, watched = true, flagsAt = 1_000))
        assertTrue(s.favorite)
        assertTrue(s.watched)
    }

    @Test fun adoptNewerServerProgress() {
        val local = LocalState(positionMs = 60_000, progressUpdatedAt = 1_000)
        val server = LocalState(positionMs = 120_000, durationMs = 3_600_000, progressUpdatedAt = 9_000, lastWatchedAt = 9_000)
        assertTrue(StateRules.adopt(local, server, pending = null))
        assertEquals(120_000, local.positionMs)
        assertEquals(9_000L, local.progressUpdatedAt)
    }

    @Test fun adoptKeepsLocalWhileItsProgressIsQueued() {
        val local = LocalState(positionMs = 60_000, progressUpdatedAt = 1_000)
        val server = LocalState(positionMs = 120_000, progressUpdatedAt = 9_000)
        assertFalse(StateRules.adopt(local, server, PendingChange(hasProgress = true)))
        assertEquals(60_000, local.positionMs)
    }

    @Test fun adoptIgnoresSameTimestampWithinAMillisecond() {
        val local = LocalState(positionMs = 60_000, progressUpdatedAt = 1_000)
        val server = LocalState(positionMs = 60_000, progressUpdatedAt = 1_001)
        assertFalse(StateRules.adopt(local, server, pending = null))
    }

    @Test fun adoptFavoriteUnlessQueued() {
        val local = LocalState(favorite = false)
        assertTrue(StateRules.adopt(local, LocalState(favorite = true), pending = null))
        assertTrue(local.favorite)

        val local2 = LocalState(favorite = false)
        assertFalse(StateRules.adopt(local2, LocalState(favorite = true), PendingChange(favorite = false)))
        assertFalse(local2.favorite)
    }

    @Test fun watchedElsewhereIsAdopted() {
        val local = LocalState(watched = false, progressUpdatedAt = 5_000)
        assertTrue(StateRules.adopt(local, LocalState(watched = true, progressUpdatedAt = 1_000), pending = null))
        assertTrue(local.watched)
    }

    @Test fun roundTripThroughFileState() {
        val s = LocalState(positionMs = 1, durationMs = 2, watched = true, favorite = true, lastWatchedAt = 1_000, progressUpdatedAt = 2_000)
        assertEquals(s, LocalState.from(s.toFileState()))
        assertNull(LocalState.from(null).lastWatchedAt)
    }
}
