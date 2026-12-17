package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import java.util.concurrent.CopyOnWriteArrayList

/** The book page, read status and rating use `/books` on 3.6.0, and `/app` before it. */
class BookPageTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient
    private val requests = CopyOnWriteArrayList<String>()
    private var version = "v3.6.0"
    private var refuse = false

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.endsWith("/healthcheck")) return json("""{"data":{"version":"$version"}}""")
                requests += "${request.method} ${request.path!!.removePrefix("/api/v1/")} ${request.body.readUtf8()}".trim()
                return when {
                    refuse -> MockResponse().setResponseCode(403)
                    request.method != "GET" -> json("[]")
                    request.path!!.contains("/app/") -> json("""{"id":7,"title":"Old","description":"D"}""")
                    else -> json("""{"id":7,"metadata":{"title":"New","description":"D"},"primaryFile":{"id":9,"bookType":"EPUB"}}""")
                }
            }
        }
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `a 3_6_0 server is asked through books`() = runBlocking {
        val book = client.book(7)
        assertEquals("New", book.title)
        assertEquals("D", book.description)
        assertEquals(9L, book.files.single { it.isPrimary }.id)
        client.updateReadStatus(7, "READ")
        client.updatePersonalRating(7, 8)
        assertEquals(
            listOf(
                "GET books/7?withDescription=true",
                """POST books/status {"bookIds":[7],"status":"READ"}""",
                """PUT books/personal-rating {"ids":[7],"rating":8}""",
            ),
            requests.toList(),
        )
    }

    @Test
    fun `an older server is asked through app`() = runBlocking {
        version = "v3.5.0"
        assertEquals("Old", client.book(7).title)
        client.updateReadStatus(7, "UNREAD")
        client.updatePersonalRating(7, 8)
        assertEquals(
            listOf("GET app/books/7", """PUT app/books/7/status {"status":"UNREAD"}""", """PUT app/books/7/rating {"rating":8}"""),
            requests.toList(),
        )
    }

    @Test
    fun `a refused change is reported on either API`() {
        refuse = true
        for (v in listOf("v3.6.0", "v3.5.0")) {
            version = v
            client = GrimmoryClient(server.url("/").toString(), store)
            assertThrows(HttpException::class.java) { runBlocking { client.updateReadStatus(7, "READ") } }
            assertThrows(HttpException::class.java) { runBlocking { client.updatePersonalRating(7, 8) } }
        }
    }
}
