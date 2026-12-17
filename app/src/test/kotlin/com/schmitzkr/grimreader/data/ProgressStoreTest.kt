package com.schmitzkr.grimreader.data

import com.schmitzkr.grimreader.core.api.SaveOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ProgressStoreTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun pageBody(page: Int): JsonObject = buildJsonObject { put("page", page) }

    private fun store(
        scope: CoroutineScope,
        online: () -> Boolean = { true },
        savePushWaitMs: Long = 50L,
        pushBody: suspend (Long, JsonObject) -> SaveOutcome,
    ): ProgressStore {
        val file = File(tempDir.root, "progress-store.json")
        return ProgressStore(
            fileProvider = { file },
            isSignedIn = { true },
            isConfigured = { true },
            isOnline = online,
            onStart = { _, _ -> },
            pushBody = pushBody,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            savePushWaitMs = savePushWaitMs,
            logWarn = { _, _ -> },
        )
    }

    @Test
    fun `concurrent saves for the same book are serialised and send the newest body`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondDone = CompletableDeferred<Unit>()
            val inFlight = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val pushedPages = Collections.synchronizedList(mutableListOf<Int>())

            val progressStore = store(scope, savePushWaitMs = 50L) { _, body ->
                val active = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(active, ::maxOf)
                try {
                    val page = body["page"]!!.jsonPrimitive.int
                    pushedPages += page
                    if (page == 1) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    } else if (page == 3) {
                        secondDone.complete(Unit)
                    }
                    SaveOutcome.ACCEPTED
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            // First save starts pushing page 1 and times out its 50ms wait while still in flight.
            assertFalse(progressStore.save("epub", 1L, pageBody(1)))
            withTimeout(2_000) { firstStarted.await() }

            // Next saves land while page 1 is still in flight; they must not start a concurrent push.
            assertFalse(progressStore.save("epub", 1L, pageBody(2)))
            assertFalse(progressStore.save("epub", 1L, pageBody(3)))
            assertEquals(1, maxConcurrent.get())

            // Release page 1: the store must skip stale page 2 and push newest page 3 next.
            releaseFirst.complete(Unit)
            withTimeout(2_000) { secondDone.await() }
            // Drain via retryPending so settle() has definitely finished.
            progressStore.retryPending()

            assertEquals(1, maxConcurrent.get())
            assertEquals(listOf(1, 3), pushedPages)
            val stored = progressStore.get("epub", 1L)!!
            assertEquals(3, stored.body["page"]!!.jsonPrimitive.int)
            assertFalse(stored.pending)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `retryPending serialises with an in-flight save and sends the newest stored body`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val inFlight = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val pushedPages = Collections.synchronizedList(mutableListOf<Int>())
            val online = AtomicBoolean(true)

            val progressStore = store(scope, online = { online.get() }, savePushWaitMs = 50L) { _, body ->
                val active = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(active, ::maxOf)
                try {
                    val page = body["page"]!!.jsonPrimitive.int
                    pushedPages += page
                    if (page == 1) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    SaveOutcome.ACCEPTED
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            assertFalse(progressStore.save("epub", 1L, pageBody(1)))
            withTimeout(2_000) { firstStarted.await() }

            // Queue a newer pending body without launching a save push, then trigger retryPending concurrently.
            progressStore.put("epub", 1L, pageBody(2), pending = true)
            val retryJob = async(Dispatchers.IO) { progressStore.retryPending() }

            // Let retryPending contend for the book lock while page 1 is still running.
            releaseFirst.complete(Unit)
            withTimeout(2_000) { retryJob.await() }

            assertEquals(1, maxConcurrent.get())
            assertEquals(listOf(1, 2), pushedPages)
            val stored = progressStore.get("epub", 1L)!!
            assertEquals(2, stored.body["page"]!!.jsonPrimitive.int)
            assertFalse(stored.pending)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `saves for different books can push concurrently`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val book1Started = CompletableDeferred<Unit>()
            val releaseBook1 = CompletableDeferred<Unit>()

            val progressStore = store(scope, savePushWaitMs = 2_000L) { bookId, _ ->
                if (bookId == 1L) {
                    book1Started.complete(Unit)
                    releaseBook1.await()
                }
                SaveOutcome.ACCEPTED
            }

            val book1Job = async(Dispatchers.IO) { progressStore.save("epub", 1L, pageBody(1)) }
            withTimeout(2_000) { book1Started.await() }

            // Book 2 must not be blocked by book 1's stalled push.
            assertTrue(withTimeout(2_000) { progressStore.save("epub", 2L, pageBody(5)) })

            releaseBook1.complete(Unit)
            assertTrue(withTimeout(2_000) { book1Job.await() })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a retryable failure stops pushing and leaves the newest body pending`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val attempts = AtomicInteger(0)
            val progressStore = store(scope, savePushWaitMs = 2_000L) { _, _ ->
                attempts.incrementAndGet()
                SaveOutcome.RETRY
            }

            assertFalse(progressStore.save("epub", 1L, pageBody(4)))
            assertEquals(1, attempts.get())
            val stored = progressStore.get("epub", 1L)!!
            assertEquals(4, stored.body["page"]!!.jsonPrimitive.int)
            assertTrue(stored.pending)
        } finally {
            scope.cancel()
        }
    }
}
