package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.facets
import com.schmitzkr.grimreader.core.api.hasBrowseApi
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.BrowsePage
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.PageResponse
import com.schmitzkr.grimreader.core.model.ServerBook
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

/** The `resources/grimmory-3.6.0` files are real answers from a 3.6.0 server holding generated books. */
class BrowseApiTest {
    private val store = object : SessionStore {
        override fun current(): Session? = null
        override fun replace(session: Session?) {}
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient

    private val asked = ConcurrentLinkedQueue<RecordedRequest>()

    @Volatile
    private var health: () -> MockResponse = { ok(saved("healthcheck")) }

    @Volatile
    private var refuseLibrary: Long? = null

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/api/v1/healthcheck" -> health()
                    "/api/v1/books/page" -> {
                        val library = url.queryParameterValues("facet").first()!!.removePrefix("library:").toLong()
                        if (library == refuseLibrary) MockResponse().setResponseCode(500)
                        else ok("""{"content":[],"page":{"number":0,"size":1,"totalElements":${library * 10}},"links":[]}""")
                    }
                    "/api/v1/app/books" ->
                        ok("""{"content":[],"page":0,"size":1,"totalElements":${url.queryParameter("libraryId")!!.toLong() * 100}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun version(name: String) = ok("""{"data":{"status":"UP","version":"$name"},"status":200}""")
    private fun saved(name: String): String =
        checkNotNull(javaClass.getResource("/grimmory-3.6.0/$name.json")) { name }.readText()

    private fun savedBook(name: String): Book =
        client.json.decodeFromString(ServerBook.serializer(), saved(name)).toBook()

    private fun savedLibrary(): BrowsePage<ServerBook> =
        client.json.decodeFromString(BrowsePage.serializer(ServerBook.serializer()), saved("books-page-library"))

    private fun paths() = asked.map { it.requestUrl!!.encodedPath }

    // ── The book format ───────────────────────────────────────────────────

    @Test
    fun `the same books read the same through either API`() {
        val old = client.json.decodeFromString(PageResponse.serializer(Book.serializer()), saved("old-books"))
        val new = savedLibrary()
        assertEquals(old.totalElements, new.page.totalElements)
        assertEquals(16, new.content.size)
        // Left out: what only one of the two sends in a list, and the two
        // ways of saying a book was never touched. Percentages are rounded.
        fun Book.comparable() = copy(
            thumbnailUrl = null, libraryName = null, subtitle = null, files = emptyList(),
            readStatus = readStatus.takeUnless { it == "UNSET" },
            readProgress = if (isAudiobook) null else readProgress?.let { Math.round(it * 10) / 10.0 },
            categories = categories.sorted(),
        )
        assertEquals(
            old.content.map { it.comparable() }.sortedBy { it.id },
            new.content.map { it.toBook().comparable() }.sortedBy { it.id },
        )
    }

    @Test
    fun `lists now carry the subtitle and an audiobook's progress`() {
        val books = savedLibrary().content.map { it.toBook() }
        assertEquals("A Very Unusual Subtitle", books.single { it.title == "Subtitled Book" }.subtitle)
        assertEquals(50.0, books.single { it.title == "Plain Audio" }.readProgress!!, 0.0)
    }

    @Test
    fun `the split files come back as one list that knows its primary`() {
        val book = savedBook("book-dual-ebook-latest")
        assertEquals("EPUB", book.primaryFileType)
        assertEquals(listOf("EPUB" to true, "AUDIOBOOK" to false), book.files.map { it.bookType to it.isPrimary })
        assertEquals(book.primaryFileId, book.ebookFileId)
        assertNull(book.downloadFileId(book.primaryFileId))
        val audio = book.files.single { it.bookType == "AUDIOBOOK" }.id
        assertEquals(audio, book.downloadFileId(audio))
    }

    @Test
    fun `a comic's file is found by its format`() {
        val book = savedBook("book-cbx")
        assertEquals(book.primaryFileId, book.fileIdFor(PageFormat.CBX))
        assertEquals("Comic Run", book.seriesName)
        assertEquals(40.0, book.readProgress!!, 0.0)
    }

    @Test
    fun `a book with next to nothing still maps`() {
        val book = client.json.decodeFromString(ServerBook.serializer(), """{"id":7,"isPhysical":true}""").toBook()
        assertEquals(Book(id = 7), book)
    }

    // ── Versions and filters ──────────────────────────────────────────────

    @Test
    fun `the browse API starts at 3_6_0`() {
        for (v in listOf("v3.6.0", "3.6", "v3.6.1", "v4.0.0", "v3.10.0", "development", "nightly-20261201")) assertTrue(v, hasBrowseApi(v))
        for (v in listOf("v3.5.0", "v3.5.9", "2.9.9", "", null)) assertFalse("$v", hasBrowseApi(v))
    }

    @Test
    fun `a facet never goes out alone`() {
        assertEquals(listOf("series:Red, White and Blue", ""), facets("series" to "Red, White and Blue"))
        assertEquals(emptyList<String>(), facets())
    }

    // ── Library counts ────────────────────────────────────────────────────

    @Test
    fun `a 3_6_0 server is counted through the browse API`() = runBlocking {
        assertEquals(mapOf(1L to 10L, 2L to 20L), client.libraryBookCounts(listOf(1, 2)))
        assertFalse("/api/v1/app/books" in paths())
        val request = asked.first { it.requestUrl!!.encodedPath == "/api/v1/books/page" }.requestUrl!!
        assertEquals(2, request.queryParameterValues("facet").size)
        assertEquals("", request.queryParameterValues("facet").last())
        assertEquals("1", request.queryParameter("size"))
    }

    @Test
    fun `an older server is still counted through app`() = runBlocking {
        health = { version("v3.5.0") }
        assertEquals(mapOf(1L to 100L), client.libraryBookCounts(listOf(1)))
        assertFalse("/api/v1/books/page" in paths())
    }

    @Test
    fun `the version is asked for once`() = runBlocking {
        client.libraryBookCounts(listOf(1, 2))
        client.libraryBookCounts(listOf(1, 2))
        assertEquals(1, paths().count { it == "/api/v1/healthcheck" })
    }

    @Test
    fun `a failed version check uses app and is asked again`() = runBlocking {
        health = { MockResponse().setResponseCode(502).setBody("<html>Bad gateway</html>") }
        assertEquals(mapOf(1L to 100L), client.libraryBookCounts(listOf(1)))
        health = { ok("<html>Sign in to continue</html>") }
        assertEquals(mapOf(1L to 100L), client.libraryBookCounts(listOf(1)))
        health = { version("v3.6.0") }
        assertEquals(mapOf(1L to 10L), client.libraryBookCounts(listOf(1)))
    }

    @Test
    fun `one failed count does not lose the others`() = runBlocking {
        refuseLibrary = 2
        assertEquals(mapOf(1L to 10L, 3L to 30L), client.libraryBookCounts(listOf(1, 2, 3)))
    }

    @Test
    fun `no libraries means no requests`() = runBlocking {
        assertTrue(client.libraryBookCounts(emptyList()).isEmpty())
        assertTrue(asked.isEmpty())
    }
}
