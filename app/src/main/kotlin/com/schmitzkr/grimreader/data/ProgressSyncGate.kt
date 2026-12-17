package com.schmitzkr.grimreader.data

import kotlinx.coroutines.Deferred

/** Outcome of a background server progress fetch that outlived the initial open wait. */
sealed interface RemoteProgress<out T> {
    data class Found<T>(val value: T) : RemoteProgress<T>
    data object None : RemoteProgress<Nothing>
    data object Unreachable : RemoteProgress<Nothing>
}

/**
 * Result of loading progress for a reader or player: [initial] is ready to open
 * at right away; [pendingRemote] is non-null when a downloaded book opened
 * quickly while the server check is still running in the background.
 */
data class ProgressLoad<T>(
    val initial: T?,
    val pendingRemote: Deferred<RemoteProgress<T>>? = null,
)

/** Action to take once a background server progress check finishes. */
sealed interface RemoteResolution<out T> {
    /** User has not moved and the server has a different position: jump there. */
    data class Jump<T>(val target: T) : RemoteResolution<T>
    /** User moved while waiting: flush their latest buffered position. */
    data class Flush<T>(val value: T) : RemoteResolution<T>
    /** Saves are now unpaused; no jump or flush needed. */
    data object Ready : RemoteResolution<Nothing>
}

/**
 * Coordinates opening quickly on a local position while a slow server progress
 * request finishes in the background, and ensures only real user movement is
 * ever saved (including on exit, whether online, offline, or unreachable).
 *
 * - While [!userMoved], nothing is saved (including on exit). If a background
 *   server response arrives with a different position, [onRemoteResolved]
 *   returns [RemoteResolution.Jump].
 * - Once [userMoved] is true, saves are held only while [waitingForRemote] is
 *   still true, then flushed once the request completes (or on exit/background).
 *
 * Single-threaded (Main-thread-only), matching [DebouncedSaver] and [PageProgressSaver].
 */
class ProgressSyncGate<T>(waitingForRemote: Boolean = false) {
    var waitingForRemote: Boolean = waitingForRemote
        private set
    var userMoved: Boolean = false
        private set
    private var heldValue: T? = null

    /**
     * Records a position update. Returns `true` iff the user has moved and no
     * background server check is still in flight (so the caller should pass
     * [value] to its saver).
     */
    fun onPositionChanged(value: T, isUserMove: Boolean): Boolean {
        if (isUserMove) userMoved = true
        if (!userMoved) return false
        if (waitingForRemote) {
            heldValue = value
            return false
        }
        return true
    }

    /** Marks that the user explicitly moved (e.g. turned a page, jumped, or sought). */
    fun markUserMoved() {
        userMoved = true
    }

    /** Called when the background server check completes. */
    fun onRemoteResolved(
        remote: RemoteProgress<T>,
        initial: T?,
        samePosition: (T?, T) -> Boolean,
    ): RemoteResolution<T> {
        if (!waitingForRemote) return RemoteResolution.Ready
        waitingForRemote = false
        val held = heldValue
        heldValue = null
        if (userMoved) {
            return if (held != null) RemoteResolution.Flush(held) else RemoteResolution.Ready
        }
        return if (remote is RemoteProgress.Found && !samePosition(initial, remote.value)) {
            RemoteResolution.Jump(remote.value)
        } else {
            RemoteResolution.Ready
        }
    }

    /**
     * Called on exit (or when backgrounding after the user moved) to decide what
     * to save. Returns `null` whenever [!userMoved], so opening and closing a
     * book without moving never overwrites progress from another device.
     */
    fun onStopOrExit(current: T?): T? {
        waitingForRemote = false
        val held = heldValue
        heldValue = null
        return if (userMoved) (held ?: current) else null
    }
}
