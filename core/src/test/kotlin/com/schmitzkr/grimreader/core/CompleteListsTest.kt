package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Lists longer than the 50 items `/app` sends at once arrive whole, each item once. */
class CompleteListsTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient
    private val requests = CopyOnWriteArrayList<HttpUrl>()

    @Before
    fun setUp() {
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    /** Serves what [ids] gives for a request, 50 to a page whatever size is asked for. */
    private fun serve(item: (Int) -> String = ::book, ids: (HttpUrl) -> List<Int>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath.endsWith("/healthcheck")) {
                    return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"data":{"version":"v3.5.0"}}""")
                }
                requests += url
                val all = ids(url)
                val page = url.queryParameter("page")?.toInt() ?: 0
                val content = all.drop(page * 50).take(50).joinToString(",") { item(it) }
                return MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"content":[$content],"page":$page,"size":50,"totalElements":${all.size}}""")
            }
        }
    }

    /** Titles run opposite to ids; all are added in the same second but the highest-numbered ten. */
    private fun book(id: Int): String {
        val added = if (id > 111) "2026-12-02T00:00:00Z" else "2026-12-01T00:00:00Z"
        return """{"id":$id,"title":"Book ${"%03d".format(999 - id)}","addedOn":"$added","seriesName":"S","seriesNumber":$id}"""
    }

    private val ids = (1..121).toList()

    /** The order by date with its ties broken another way on each page, so pages overlap and leave gaps. */
    private fun shuffledTies(url: HttpUrl): List<Int> {
        val page = url.queryParameter("page")!!.toInt()
        return (112..121).toList() + (1..111).toList().let { it.drop(page * 7) + it.take(page * 7) }
    }

    @Test
    fun `a list that fits one page takes one request`() = runBlocking {
        serve { (1..50).toList() }
        assertEquals(50, client.allBooks(libraryId = 1, sort = "title", dir = "asc").size)
        assertEquals(1, requests.size)
    }

    @Test
    fun `a long list by title keeps the server's order`() = runBlocking {
        serve { ids.reversed() }
        assertEquals(ids.reversed().map { it.toLong() }, client.allBooks(sort = "title", dir = "asc").map { it.id })
        assertEquals(3, requests.size)
    }

    @Test
    fun `books that move between pages are neither lost nor repeated`() = runBlocking {
        serve { url -> if (url.queryParameter("sort") == "title") ids.reversed() else shuffledTies(url) }
        val books = client.allBooks(libraryId = 3, sort = "addedon", dir = "desc").map { it.id.toInt() }
        assertEquals(ids, books.sorted())
        assertEquals("the newest ten come first", (112..121).toSet(), books.take(10).toSet())
    }

    @Test
    fun `filters go with every page of every order`() = runBlocking {
        serve { ids }
        client.allBooks(libraryId = 3, sort = "addedon", dir = "desc", fileType = "EPUB", status = "READ")
        assertTrue(requests.size > 3)
        requests.forEach {
            assertEquals("3", it.queryParameter("libraryId"))
            assertEquals("EPUB", it.queryParameter("fileType"))
            assertEquals("READ", it.queryParameter("status"))
        }
    }

    @Test
    fun `unread books are picked out here, with those whose status was cleared`() = runBlocking {
        val statuses = mapOf(1 to "\"READ\"", 2 to "null", 3 to "\"UNREAD\"", 4 to "\"UNSET\"", 5 to "\"READING\"")
        serve(item = { """{"id":$it,"title":"Book $it","readStatus":${statuses[it]}}""" }) { statuses.keys.toList() }
        val unread = client.allBooks(libraryId = 1, sort = "title", dir = "asc", status = "UNREAD,UNSET")
        assertEquals(listOf(2L, 3L, 4L), unread.map { it.id })
        requests.forEach { assertEquals(null, it.queryParameter("status")) }
    }

    @Test
    fun `a long list starting with opened books shows no empty start`() = runBlocking {
        val previews = mutableListOf<Int>()
        serve(item = { """{"id":$it,"title":"Book ${"%03d".format(it)}","readStatus":${if (it <= 50) "\"READ\"" else "null"}}""" }) { (1..600).toList() }
        val unread = client.allBooks(sort = "title", dir = "asc", status = "UNREAD,UNSET") { previews += it.size }
        assertEquals(550, unread.size)
        assertEquals(emptyList<Int>(), previews)
    }

    @Test
    fun `an author's name never goes out alone`() = runBlocking {
        serve { listOf(1) }
        client.allBooks(authors = listOf("Doe, Jane"))
        assertEquals(listOf("Doe, Jane", ""), requests.single().queryParameterValues("authors"))
    }

    @Test
    fun `only a long list shows its start early`() = runBlocking {
        val previews = mutableListOf<Int>()
        serve { ids }
        client.allBooks(sort = "title", dir = "asc") { previews += it.size }
        assertEquals(emptyList<Int>(), previews)

        serve { (1..600).toList() }
        assertEquals(600, client.allBooks(sort = "title", dir = "asc") { previews += it.size }.size)
        assertEquals(listOf(50), previews)
    }

    @Test
    fun `a magic shelf skips a server that ignores its filter`() = runBlocking {
        // `/app/books` answering with the whole library, not the shelf.
        serve { url -> if (url.encodedPath.endsWith("/app/books")) (1..500).toList() else ids }
        assertEquals(ids, client.allMagicShelfBooks(7).map { it.id.toInt() }.sorted())
    }

    @Test
    fun `a series with repeated numbers is completed by title`() = runBlocking {
        serve { url -> if (url.queryParameter("sort") == "title") ids.reversed() else shuffledTies(url) }
        assertEquals(ids, client.allSeriesBooks("S").map { it.id.toInt() })
    }

    @Test
    fun `the series list is whole and newest first`() = runBlocking {
        serve(item = { """{"seriesName":"S$it","bookCount":1,"latestAddedOn":"${if (it == 60) "2026-12-02" else "2026-12-01"}T00:00:00Z"}""" }) { ids }
        val series = client.allSeries()
        assertEquals(121, series.size)
        assertEquals("S60", series.first().seriesName)
    }
}
