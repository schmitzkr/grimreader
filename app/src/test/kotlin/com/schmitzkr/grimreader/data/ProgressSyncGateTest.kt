package com.schmitzkr.grimreader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressSyncGateTest {
    @Test
    fun `holds opening relocation and jumps when server returns a different position`() {
        val gate = ProgressSyncGate<String>(waitingForRemote = true)

        // Initial render relocation must not save or count as a user move.
        assertFalse(gate.onPositionChanged("cfi-1", isUserMove = false))
        assertFalse(gate.userMoved)

        val res = gate.onRemoteResolved(RemoteProgress.Found("cfi-20"), initial = "cfi-1") { a, b -> a == b }
        assertEquals(RemoteResolution.Jump("cfi-20"), res)
        assertFalse(gate.waitingForRemote)

        // Relocation caused by the jump itself still does not save until the user moves.
        assertFalse(gate.onPositionChanged("cfi-20", isUserMove = false))

        // Subsequent user move saves normally.
        assertTrue(gate.onPositionChanged("cfi-21", isUserMove = true))
    }

    @Test
    fun `does not jump when server returns the same position we opened at`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        val res = gate.onRemoteResolved(RemoteProgress.Found(5), initial = 5) { a, b -> a == b }
        assertEquals(RemoteResolution.Ready, res)
        assertFalse(gate.waitingForRemote)
    }

    @Test
    fun `user move while waiting suppresses jump and flushes newest buffered position`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)

        assertFalse(gate.onPositionChanged(1, isUserMove = false))
        assertFalse(gate.onPositionChanged(2, isUserMove = true))
        assertFalse(gate.onPositionChanged(3, isUserMove = true))
        assertTrue(gate.userMoved)

        // Even though server returned a different page, user moved so their newest page wins.
        val res = gate.onRemoteResolved(RemoteProgress.Found(20), initial = 1) { a, b -> a == b }
        assertEquals(RemoteResolution.Flush(3), res)
        assertFalse(gate.waitingForRemote)
    }

    @Test
    fun `unreachable server flushes buffered user move and unpauses saves`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        assertFalse(gate.onPositionChanged(4, isUserMove = true))

        val res = gate.onRemoteResolved(RemoteProgress.Unreachable, initial = 1) { a, b -> a == b }
        assertEquals(RemoteResolution.Flush(4), res)
        assertFalse(gate.waitingForRemote)
        assertTrue(gate.onPositionChanged(5, isUserMove = true))
    }

    @Test
    fun `unreachable server without user move saves nothing including on exit`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        assertFalse(gate.onPositionChanged(1, isUserMove = false))

        val res = gate.onRemoteResolved(RemoteProgress.Unreachable, initial = 1) { a, b -> a == b }
        assertEquals(RemoteResolution.Ready, res)
        assertFalse(gate.waitingForRemote)
        // Layout reflow / re-report without a user move still does not save.
        assertFalse(gate.onPositionChanged(1, isUserMove = false))
        assertNull(gate.onStopOrExit(current = 1))
    }

    @Test
    fun `exiting while waiting without moving skips the exit save`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        assertFalse(gate.onPositionChanged(1, isUserMove = false))

        assertNull(gate.onStopOrExit(current = 1))
        assertFalse(gate.waitingForRemote)
    }

    @Test
    fun `exiting while waiting after moving returns the user's newest position`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        assertFalse(gate.onPositionChanged(6, isUserMove = true))

        assertEquals(6, gate.onStopOrExit(current = 6))
        assertFalse(gate.waitingForRemote)
    }

    @Test
    fun `offline open without moving saves nothing including on exit`() {
        val gate = ProgressSyncGate<String>(waitingForRemote = false)
        // Opening render and layout reflows never save while !userMoved.
        assertFalse(gate.onPositionChanged("cfi-1", isUserMove = false))
        assertFalse(gate.onPositionChanged("cfi-1-reflow", isUserMove = false))
        assertNull(gate.onStopOrExit(current = "cfi-1-reflow"))
    }

    @Test
    fun `explicit markUserMoved enables saving on the resulting relocation and on exit`() {
        val gate = ProgressSyncGate<String>(waitingForRemote = false)
        assertFalse(gate.onPositionChanged("cfi-1", isUserMove = false))

        // Simulates reader.js calling onUserMoved() before onRelocated() fires.
        gate.markUserMoved()
        assertTrue(gate.onPositionChanged("cfi-2", isUserMove = false))
        assertEquals("cfi-2", gate.onStopOrExit(current = "cfi-2"))
    }

    @Test
    fun `a further page on the opening screen is saved, on exit too`() {
        val gate = ProgressSyncGate<Int>()
        assertTrue(gate.onShownPastOpening(11))
        assertEquals(11, gate.onStopOrExit(current = 11))
    }

    @Test
    fun `a further page on the opening screen does not stop a jump to the server's position`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        assertFalse(gate.onShownPastOpening(11))
        assertFalse(gate.userMoved)

        val res = gate.onRemoteResolved(RemoteProgress.Found(20), initial = 10) { a, b -> a == b }
        assertEquals(RemoteResolution.Jump(20), res)
        assertNull(gate.onStopOrExit(current = 20))
    }

    @Test
    fun `a further page on the opening screen is saved once the server has nothing newer`() {
        for (answer in listOf<RemoteProgress<Int>>(RemoteProgress.Found(10), RemoteProgress.None)) {
            val gate = ProgressSyncGate<Int>(waitingForRemote = true)
            assertFalse(gate.onShownPastOpening(11))
            assertEquals(RemoteResolution.Flush(11), gate.onRemoteResolved(answer, initial = 10) { a, b -> a == b })
            assertEquals(11, gate.onStopOrExit(current = 11))
        }
    }

    @Test
    fun `a further page on the opening screen is not saved when the check fails or the book closes first`() {
        val failed = ProgressSyncGate<Int>(waitingForRemote = true)
        failed.onShownPastOpening(11)
        assertEquals(RemoteResolution.Ready, failed.onRemoteResolved(RemoteProgress.Unreachable, initial = 10) { a, b -> a == b })
        assertNull(failed.onStopOrExit(current = 11))

        val closed = ProgressSyncGate<Int>(waitingForRemote = true)
        closed.onShownPastOpening(11)
        assertNull(closed.onStopOrExit(current = 11))
    }

    @Test
    fun `going back to one page while waiting forgets the further page`() {
        val gate = ProgressSyncGate<Int>(waitingForRemote = true)
        gate.onShownPastOpening(11)
        assertFalse(gate.onPositionChanged(10, isUserMove = false))
        assertEquals(RemoteResolution.Ready, gate.onRemoteResolved(RemoteProgress.Found(10), initial = 10) { a, b -> a == b })
    }
}
