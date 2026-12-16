package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.SaveOutcome
import com.schmitzkr.grimreader.core.api.ServerProgress
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionEvents
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.saveOutcome
import com.schmitzkr.grimreader.core.api.serverProgress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** A gateway answering in the server's place must not end the session or settle a save. */
class GatewayTest {
    private val home = MockWebServer()
    private val gateway = MockWebServer()
    private val events = SessionEvents()
    private val store = object : SessionStore {
        private var session: Session? = Session("tok", "refresh", null)
        override fun current(): Session? = session
        override fun replace(session: Session?) {
            this.session = session
        }
    }
    private lateinit var client: GrimmoryClient

    @Before
    fun setUp() {
        home.start()
        gateway.start()
        client = GrimmoryClient(home.url("/").toString(), store, events)
    }

    @After
    fun tearDown() {
        home.shutdown()
        gateway.shutdown()
    }

    private fun getBooks() =
        client.okHttp.newCall(Request.Builder().url(home.url("/api/v1/books")).build()).execute().close()

    private fun assertStillSignedIn() {
        assertFalse(events.expired.value)
        assertEquals("tok", store.current()?.accessToken)
    }

    private fun redirectToGateway() =
        MockResponse().setResponseCode(302).setHeader("Location", gateway.url("/login").toString())

    @Test
    fun `a refresh refused by a gateway keeps the session`() {
        val answers = listOf(
            MockResponse().setResponseCode(401),
            MockResponse().setResponseCode(403).setBody("<html>Sign in</html>"),
            MockResponse().setResponseCode(401).setBody("""{"status":401,"message":"Unauthorized"}"""),
        )
        for (refresh in answers) {
            home.enqueue(MockResponse().setResponseCode(401))
            home.enqueue(refresh)
            getBooks()
            assertStillSignedIn()
        }
        assertEquals(6, home.requestCount)
    }

    @Test
    fun `a redirected refresh keeps the session and is not followed`() {
        home.enqueue(MockResponse().setResponseCode(401))
        home.enqueue(redirectToGateway())
        getBooks()
        assertStillSignedIn()
        assertEquals(0, gateway.requestCount)
    }

    @Test
    fun `a save redirected to another site fails instead of looking saved`() {
        home.enqueue(redirectToGateway())
        gateway.enqueue(MockResponse().setBody("<html>Sign in</html>"))
        assertThrows(IOException::class.java) {
            runBlocking { client.api.updateProgress(1, JsonObject(emptyMap())) }
        }
        assertStillSignedIn()
    }

    @Test
    fun `a redirect within the server is still followed`() {
        home.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/api/v1/books/page"))
        home.enqueue(MockResponse().setBody("ok"))
        getBooks()
        assertEquals(2, home.requestCount)
    }

    @Test
    fun `only the server's own refusal drops a save`() {
        fun refused(body: String) =
            saveOutcome(Response.error<Unit>(403, body.toResponseBody("application/json".toMediaType())))
        assertEquals(
            SaveOutcome.REJECTED,
            refused("""{"status":403,"message":"Access denied.","timestamp":"2026-12-16T10:00:00"}"""),
        )
        assertEquals(SaveOutcome.RETRY, refused("<html>Forbidden</html>"))
        assertEquals(SaveOutcome.RETRY, refused(""))
    }

    @Test
    fun `only the server's own 404 means there is no position`() {
        fun notFound(body: String) =
            serverProgress(Response.error<JsonObject>(404, body.toResponseBody("text/plain".toMediaType())))
        assertEquals(
            ServerProgress.None,
            notFound("""{"status":404,"message":"Book not found","timestamp":"2026-12-16T10:00:00"}"""),
        )
        assertEquals(ServerProgress.Unreachable, notFound("404 page not found"))
        assertEquals(ServerProgress.Unreachable, notFound(""))
    }

    @Test
    fun `a position from the server is found`() {
        val body = JsonObject(emptyMap())
        assertEquals(ServerProgress.Found(body), serverProgress(Response.success(body)))
    }

    @Test
    fun `a web page is not an accepted save`() {
        assertEquals(SaveOutcome.ACCEPTED, saveOutcome(Response.success(Unit)))
        assertEquals(
            SaveOutcome.RETRY,
            saveOutcome(Response.success(Unit, headersOf("Content-Type", "text/html; charset=utf-8"))),
        )
    }
}
