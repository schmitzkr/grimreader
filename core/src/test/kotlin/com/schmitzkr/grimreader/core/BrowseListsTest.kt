package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.browseSort
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Every book list goes through `/books/page` on 3.6.0, and through `/app` before it. */
class BrowseListsTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient
    private val requests = CopyOnWriteArrayList<HttpUrl>()
    private var version = "v3.6.0"
    private var total = 3

    /** A book's `readStatus`, as JSON. */
    private var status: (Int) -> String = { "\"READING\"" }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath.endsWith("/healthcheck")) return json("""{"data":{"version":"$version"}}""")
                requests += url
                val page = url.queryParameter("page")?.toInt() ?: 0
                val size = url.queryParameter("size")?.toInt() ?: 0
                if (url.encodedPath != "/api/v1/books/page") {
                    return json(if (url.encodedPath.endsWith("recently-added") || url.encodedPath.endsWith("random")) "[]" else """{"content":[],"totalElements":0}""")
                }
                if (size > 100) return MockResponse().setResponseCode(400)
                val content = (1..total).drop(page * size).take(size).joinToString(",") {
                    """{"id":$it,"metadata":{"title":"Book $it"},"readStatus":${status(it)},"lastReadTime":"2026-12-${10 + it % 20}T00:00:00Z"}"""
                }
                return json("""{"content":[$content],"page":{"number":$page,"size":$size,"totalElements":$total}}""")
            }
        }
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun only(): HttpUrl = requests.single()

    @Test
    fun `every filter becomes a facet`() = runBlocking {
        client.allBooks(libraryId = 3, shelfId = 4, authors = listOf("Doe, Jane"), fileType = "EPUB,FB2", status = "READ", sort = "title", dir = "asc")
        assertEquals(
            listOf("library:3", "shelf:4", "author:Doe, Jane", "file_type:EPUB", "file_type:FB2", "read_status:READ", ""),
            only().queryParameterValues("facet"),
        )
        assertEquals("title", only().queryParameter("sort"))
    }

    @Test
    fun `orders translate to the new keys`() {
        assertEquals("-addedOn", browseSort(null, null))
        assertEquals("addedOn", browseSort("addedon", "asc"))
        assertEquals("-title", browseSort("title", "desc"))
        assertEquals("seriesName,seriesNumber", browseSort("series", "asc"))
    }

    @Test
    fun `a long list is read once through, in the server's order`() = runBlocking {
        total = 250
        assertEquals((1L..250L).toList(), client.allBooks(libraryId = 1).map { it.id })
        assertEquals(listOf("0", "1", "2"), requests.map { it.queryParameter("page") }.sortedBy { it })
    }

    @Test
    fun `unread books are still picked out here`() = runBlocking {
        status = { if (it == 1) "\"READ\"" else if (it == 2) "null" else "\"UNSET\"" }
        assertEquals(listOf(2L, 3L), client.allBooks(libraryId = 1, status = "UNREAD,UNSET").map { it.id })
        assertEquals(listOf("library:1", ""), only().queryParameterValues("facet"))
    }

    @Test
    fun `Continue asks for the last read and no more than it shows`() = runBlocking {
        val books = client.inProgressBooks(listOf("AUDIOBOOK"), 20)
        assertEquals(listOf(3L, 2L, 1L), books.map { it.id })
        assertEquals("-lastReadTime", only().queryParameter("sort"))
        assertEquals("20", only().queryParameter("size"))
        assertEquals(listOf("read_status:READING", "read_status:RE_READING", "file_type:AUDIOBOOK", ""), only().queryParameterValues("facet"))
    }

    @Test
    fun `series, magic shelves, search and the Home rows use the new API`() = runBlocking {
        client.allSeriesBooks("Red, White and Blue")
        client.allMagicShelfBooks(7)
        client.magicShelfSample(7, 500)
        client.searchBooks("a & b")
        client.recentlyAddedBooks(20)
        client.randomBooks(40)
        assertTrue(requests.all { it.encodedPath == "/api/v1/books/page" })
        assertEquals("series:Red, White and Blue", requests[0].queryParameter("facet"))
        assertEquals("seriesNumber,title", requests[0].queryParameter("sort"))
        assertEquals("shelf:magic:7", requests[1].queryParameter("facet"))
        assertEquals("a sample is held to what the server allows", "100", requests[2].queryParameter("size"))
        assertEquals("a & b", requests[3].queryParameter("query"))
        assertEquals("-addedOn", requests[4].queryParameter("sort"))
        assertEquals("random", requests[5].queryParameter("sort"))
    }

    @Test
    fun `an older server gets only app requests`() = runBlocking {
        version = "v3.5.0"
        client.allBooks(libraryId = 1)
        client.allSeriesBooks("S")
        client.allMagicShelfBooks(7)
        client.magicShelfSample(7, 20)
        client.searchBooks("q")
        client.recentlyAddedBooks(20)
        client.randomBooks(40)
        client.inProgressBooks(listOf("AUDIOBOOK"), 20)
        assertEquals(8, requests.size)
        assertTrue(requests.all { it.encodedPath.startsWith("/api/v1/app/") })
    }

    @Test
    fun `an unreachable server fails at the version check`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.requestUrl!!
                return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
        }
        val failure = runCatching { client.searchBooks("q") }.exceptionOrNull()
        assertTrue("$failure", failure is IOException)
        assertTrue(requests.all { it.encodedPath.endsWith("/healthcheck") })
        assertEquals(emptyMap<Long, Long>(), client.libraryBookCounts(listOf(1)))
    }
}
