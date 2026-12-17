package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionEvents
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.model.AuthTokens
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** When a 401 is a real expiry and when it is not. */
class SessionExpiryTest {
    private val server = MockWebServer()
    private val events = SessionEvents()

    private class MemoryStore(private var session: Session?) : SessionStore {
        override fun current(): Session? = session
        override fun replace(session: Session?) {
            this.session = session
        }
    }

    private fun client(store: SessionStore) = GrimmoryClient(server.url("/").toString(), store, events)

    private fun GrimmoryClient.get(path: String) =
        okHttp.newCall(Request.Builder().url(server.url(path)).build()).execute()

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `a 401 to a request sent with no session is not an expiry`() {
        server.enqueue(MockResponse().setResponseCode(401))
        val response = client(MemoryStore(null)).get("/api/v1/books")
        assertEquals(401, response.code)
        assertFalse(events.expired.value)
        // Nothing to refresh with, so nothing was tried.
        assertEquals(1, server.requestCount)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `a rejected refresh clears the session and marks it expired`() {
        server.enqueue(MockResponse().setResponseCode(401)) // the request
        server.enqueue( // the refresh
            MockResponse().setResponseCode(401)
                .setBody("""{"status":401,"message":"Invalid credentials","timestamp":"2026-12-16T10:00:00"}"""),
        )
        val store = MemoryStore(Session("old", "refresh", expiresAt = null))
        val response = client(store).get("/api/v1/books")
        assertEquals(401, response.code)
        assertTrue(events.expired.value)
        assertNull(store.current())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a refresh the server could not serve keeps the session and is not an expiry`() {
        server.enqueue(MockResponse().setResponseCode(401)) // the request
        server.enqueue(MockResponse().setResponseCode(503)) // the refresh
        val store = MemoryStore(Session("old", "refresh", expiresAt = null))
        client(store).get("/api/v1/books")
        assertFalse(events.expired.value)
        assertEquals("old", store.current()?.accessToken)
    }

    @Test
    fun `a new session or a deliberate sign-out clears the expiry`() {
        val client = client(MemoryStore(null))
        events.signalExpired()
        assertTrue(events.expired.value)
        client.storeTokens(AuthTokens("new", "refresh"))
        assertFalse(events.expired.value)

        events.signalExpired()
        client.clearSession()
        assertFalse(events.expired.value)
    }

    @Test
    fun `fetchBytes carries the bearer and returns the body`() {
        server.enqueue(MockResponse().setBody("art"))
        val client = client(MemoryStore(Session("tok", "refresh", expiresAt = null)))
        val bytes = runBlocking { client.fetchBytes(server.url("/api/v1/media/book/1/cover").toString()) }
        assertArrayEquals("art".toByteArray(), bytes)
        assertEquals("Bearer tok", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `fetchBytes fails on a refused request`() {
        server.enqueue(MockResponse().setResponseCode(404))
        val client = client(MemoryStore(Session("tok", "refresh", expiresAt = null)))
        assertThrows(IOException::class.java) {
            runBlocking { client.fetchBytes(server.url("/api/v1/media/book/1/cover").toString()) }
        }
    }

    @Test
    fun `proactive refresh failure cools down and fails fast without expiring the session`() {
        val nowNanos = 0L
        val deadServer = MockWebServer()
        deadServer.start()
        val deadUrl = deadServer.url("/").toString()
        deadServer.shutdown()

        val expired = Session("old", "refresh", expiresAt = Instant.now().minusSeconds(300))
        val store = MemoryStore(expired)
        val c = GrimmoryClient(
            serverUrl = deadUrl,
            store = store,
            events = events,
            clockNanos = { nowNanos },
            refreshCooldownNanos = TimeUnit.SECONDS.toNanos(10),
        )
        assertThrows(IOException::class.java) {
            c.okHttp.newCall(Request.Builder().url("${deadUrl}api/v1/books").build()).execute()
        }
        assertFalse(events.expired.value)
        assertEquals("old", store.current()?.accessToken)

        // A second call during cooldown fails immediately without hanging on refresh again.
        assertThrows(IOException::class.java) {
            c.okHttp.newCall(Request.Builder().url("${deadUrl}api/v1/books").build()).execute()
        }
        assertFalse(events.expired.value)
        assertEquals("old", store.current()?.accessToken)
    }

    @Test
    fun `resetBackoff allows proactive refresh immediately after a prior failure`() {
        val nowNanos = 0L
        val expired = Session("old", "refresh", expiresAt = Instant.now().minusSeconds(300))
        val store = MemoryStore(expired)
        val c = GrimmoryClient(
            serverUrl = server.url("/").toString(),
            store = store,
            events = events,
            clockNanos = { nowNanos },
            refreshCooldownNanos = TimeUnit.SECONDS.toNanos(30),
        )
        // First proactive refresh returns 503 (sets cooldown), request itself returns 503.
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))
        c.get("/api/v1/books").close()
        assertEquals(2, server.requestCount)

        // Second call during cooldown skips proactive refresh and goes straight to the endpoint.
        server.enqueue(MockResponse().setResponseCode(503))
        c.get("/api/v1/books").close()
        assertEquals(3, server.requestCount)

        // Reset backoff (as an explicit retry or network change does): next call refreshes immediately.
        c.resetBackoff()
        server.enqueue(MockResponse().setBody("""{"accessToken":"fresh","refreshToken":"refresh2","expires":7200}"""))
        server.enqueue(MockResponse().setBody("[]"))
        val ok = c.get("/api/v1/books")
        assertEquals(200, ok.code)
        ok.close()
        assertEquals("fresh", store.current()?.accessToken)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `resetBackoff and clearSession do not block while a refresh is in flight`() {
        val refreshStarted = CountDownLatch(1)
        val allowRefreshToFinish = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/refresh" -> {
                    refreshStarted.countDown()
                    allowRefreshToFinish.await(5, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(503)
                }
                else -> MockResponse().setResponseCode(503)
            }
        }
        val expired = Session("old", "refresh", expiresAt = Instant.now().minusSeconds(300))
        val c = client(MemoryStore(expired))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val requestFuture = pool.submit { c.get("/api/v1/books").close() }
            assertTrue("refresh should have started", refreshStarted.await(5, TimeUnit.SECONDS))

            // Both calls must complete immediately even though refreshBlocking holds refreshLock.
            val clearFuture = pool.submit {
                c.resetBackoff()
                c.clearSession()
            }
            clearFuture.get(1, TimeUnit.SECONDS)

            allowRefreshToFinish.countDown()
            requestFuture.get(5, TimeUnit.SECONDS)
        } finally {
            allowRefreshToFinish.countDown()
            pool.shutdownNow()
        }
    }
}
