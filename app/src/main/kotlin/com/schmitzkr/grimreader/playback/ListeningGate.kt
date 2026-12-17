package com.schmitzkr.grimreader.playback

import com.schmitzkr.grimreader.data.ProgressSyncGate
import com.schmitzkr.grimreader.data.RemoteProgress
import com.schmitzkr.grimreader.data.RemoteResolution
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.abs

/**
 * Decides when one audiobook's position may be saved, on top of
 * [ProgressSyncGate]. Opened at [openedAtMs], with [waitingForServer] true
 * when a slow server check is still running behind a downloaded book.
 *
 * Audio moves on by itself, so while that check runs only a seek counts as
 * the listener's own move; playing on must not outrank a newer position from
 * another device. Once it is over, [MOVED_MS] of listening counts too.
 *
 * Main thread only.
 */
class ListeningGate(private var openedAtMs: Long = 0L, waitingForServer: Boolean = false) {
    private val gate = ProgressSyncGate<Long>(waitingForServer)
    private val items = CompletableDeferred<Unit>()

    /** The player now has this book's own items, so a jump would land on them. */
    fun itemsSet() { items.complete(Unit) }

    /** The listener chose a place. It stands whatever the server says, so saves need not wait for it. */
    fun seeked() = gate.markUserMoved()

    fun shouldSave(positionMs: Long): Boolean =
        if (gate.waitingForRemote) gate.userMoved && gate.onStopOrExit(positionMs) != null
        else gate.onPositionChanged(positionMs, isUserMove = abs(positionMs - openedAtMs) >= MOVED_MS)

    /**
     * Ends the wait with the server's position, and returns where to jump,
     * or null to stay. An answer that beats the book's items to the player
     * waits for them here.
     */
    suspend fun serverAnswered(remote: RemoteProgress<Long>): Long? {
        items.await()
        val resolution = gate.onRemoteResolved(remote, openedAtMs) { a, b -> abs((a ?: 0L) - b) < MOVED_MS }
        val target = (resolution as? RemoteResolution.Jump)?.target ?: return null
        openedAtMs = target
        return target
    }

    private companion object {
        const val MOVED_MS = 5_000L
    }
}
