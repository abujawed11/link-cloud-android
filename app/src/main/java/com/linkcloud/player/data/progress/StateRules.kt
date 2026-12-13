package com.linkcloud.player.data.progress

import com.linkcloud.player.data.api.FileState
import com.linkcloud.player.data.library.Dates

/** A file's watch state as the app holds it (times in epoch ms). */
data class LocalState(
    var positionMs: Long = 0,
    var durationMs: Long = 0,
    var watched: Boolean = false,
    var favorite: Boolean = false,
    var lastWatchedAt: Long? = null,
    var progressUpdatedAt: Long? = null,
) {
    fun toFileState() = FileState(
        positionMs = positionMs,
        durationMs = durationMs,
        watched = watched,
        favorite = favorite,
        lastWatchedAt = lastWatchedAt?.let(Dates::iso),
        progressUpdatedAt = progressUpdatedAt?.let(Dates::iso),
    )

    companion object {
        fun from(s: FileState?) = if (s == null) LocalState() else LocalState(
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            watched = s.watched,
            favorite = s.favorite,
            lastWatchedAt = Dates.parse(s.lastWatchedAt),
            progressUpdatedAt = Dates.parse(s.progressUpdatedAt),
        )
    }
}

/** A change not yet confirmed by the server (one per file; newest values win). */
data class PendingChange(
    var hasProgress: Boolean = false,
    var positionMs: Long = 0,
    var durationMs: Long = 0,
    var progressAt: Long = 0,
    var lastWatchedAt: Long? = null,
    var watched: Boolean? = null,
    var favorite: Boolean? = null,
    var flagsAt: Long = 0,
    /** Bumped on every change, so a send only clears what it actually sent. */
    var version: Int = 0,
    /** Queue order. */
    var seq: Long = 0,
)

/**
 * The server's rules for watch state (backend stateController.js), applied
 * locally so the app never waits on the network. Same as the Windows app's
 * ProgressSync.
 */
object StateRules {
    /** Past this fraction a file counts as watched and its resume point is cleared. */
    const val WATCHED_FRACTION = 0.95

    fun applyProgress(state: LocalState, positionMs: Long, durationMs: Long, at: Long, lastWatchedAt: Long?) {
        val finished = durationMs > 0 && positionMs >= durationMs * WATCHED_FRACTION
        if (finished) state.watched = true
        state.positionMs = if (finished) 0 else positionMs
        if (durationMs > 0) state.durationMs = durationMs
        if (positionMs > 0) state.lastWatchedAt = lastWatchedAt ?: at
        state.progressUpdatedAt = at
    }

    fun applyWatched(state: LocalState, watched: Boolean, at: Long) {
        state.watched = watched
        state.positionMs = 0
        if (state.progressUpdatedAt.let { it == null || it < at }) state.progressUpdatedAt = at
        if (watched && state.lastWatchedAt == null) state.lastWatchedAt = at
    }

    /** Lays a queued change over the server's state, so it doesn't flicker back to the old value. */
    fun applyPending(state: LocalState, change: PendingChange) {
        // Flags first, then the resume point - the order they are sent in.
        change.watched?.let { applyWatched(state, it, change.flagsAt) }
        change.favorite?.let { state.favorite = it }
        if (change.hasProgress && state.progressUpdatedAt.let { it == null || change.progressAt >= it }) {
            applyProgress(state, change.positionMs, change.durationMs, change.progressAt, change.lastWatchedAt)
        }
    }

    /**
     * Takes what the server answered where it is newer than the local copy
     * (another device's later resume point, or flags changed elsewhere).
     * Returns true if [local] changed.
     */
    fun adopt(local: LocalState, server: LocalState, pending: PendingChange?): Boolean {
        var changed = false
        val serverAt = server.progressUpdatedAt
        val localAt = local.progressUpdatedAt
        if (serverAt != null && (localAt == null || serverAt > localAt + 1) && pending?.hasProgress != true) {
            local.positionMs = server.positionMs
            local.durationMs = server.durationMs
            local.lastWatchedAt = server.lastWatchedAt
            local.progressUpdatedAt = serverAt
            local.watched = server.watched
            changed = true
        }
        if (pending?.watched == null && local.watched != server.watched && server.watched) {
            local.watched = true // reached 95 % on another device
            changed = true
        }
        if (pending?.favorite == null && local.favorite != server.favorite) {
            local.favorite = server.favorite
            changed = true
        }
        return changed
    }
}
