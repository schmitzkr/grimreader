package com.schmitzkr.grimreader.playback

import com.schmitzkr.grimreader.data.RemoteProgress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListeningGateTest {
    private fun waiting(openedAtMs: Long = 60_000L) =
        ListeningGate(openedAtMs, waitingForServer = true).apply { itemsSet() }

    @Test
    fun `playing on while the server check runs does not outrank a newer position`() = runTest {
        val gate = waiting()
        assertFalse(gate.shouldSave(80_000L)) // 20 s played, or a pause there
        assertEquals(900_000L, gate.serverAnswered(RemoteProgress.Found(900_000L)))
        // Landing there is not listening; five more seconds is.
        assertFalse(gate.shouldSave(900_000L))
        assertTrue(gate.shouldSave(905_000L))
    }

    @Test
    fun `a seek while waiting keeps the listener's place and saves at once`() = runTest {
        val gate = waiting()
        gate.seeked()
        assertTrue(gate.shouldSave(300_000L))
        assertNull(gate.serverAnswered(RemoteProgress.Found(900_000L)))
        assertTrue(gate.shouldSave(301_000L))
    }

    @Test
    fun `a seek not yet saved still rules out the jump`() = runTest {
        val gate = waiting()
        gate.seeked()
        assertNull(gate.serverAnswered(RemoteProgress.Found(900_000L)))
        assertTrue(gate.shouldSave(300_000L))
    }

    @Test
    fun `what was played while waiting is saved once the check ends without a newer position`() = runTest {
        for (answer in listOf<RemoteProgress<Long>>(RemoteProgress.Unreachable, RemoteProgress.None, RemoteProgress.Found(61_000L))) {
            val gate = waiting()
            assertNull(gate.serverAnswered(answer))
            assertFalse(gate.shouldSave(64_000L))
            assertTrue(gate.shouldSave(80_000L))
        }
    }

    @Test
    fun `an answer that beats the book's items waits for them and is still used`() = runTest {
        val gate = ListeningGate(60_000L, waitingForServer = true)
        val jump = async { gate.serverAnswered(RemoteProgress.Found(900_000L)) }
        runCurrent()
        assertFalse(jump.isCompleted)
        gate.itemsSet()
        assertEquals(900_000L, jump.await())
        assertTrue(gate.shouldSave(910_000L))
    }

    @Test
    fun `with no check running five seconds of listening or a seek is saved`() {
        val gate = ListeningGate(60_000L)
        assertFalse(gate.shouldSave(64_000L))
        assertTrue(gate.shouldSave(65_000L))

        val sought = ListeningGate(60_000L)
        sought.seeked()
        assertTrue(sought.shouldSave(61_000L))
    }
}
