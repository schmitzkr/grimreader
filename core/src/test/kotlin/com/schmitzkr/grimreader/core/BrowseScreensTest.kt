package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.requestSizedGroups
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
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList

/** Series, authors, shelves and filters use `/books` and its neighbours on 3.6.0, and `/app` before it. */
class BrowseScreensTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient
    private val requests = CopyOnWriteArrayList<HttpUrl>()
    private var version = "v3.6.0"
    private var answer: (HttpUrl) -> String? = { null }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath.endsWith("/healthcheck")) return json("""{"data":{"version":"$version"}}""")
                requests += url
                return answer(url)?.let(::json) ?: MockResponse().setResponseCode(500)
            }
        }
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun facet(vararg values: Pair<String, Int>, next: Boolean = false) =
        """{"links":[{"rel":"self"}${if (next) """,{"rel":"next"}""" else ""}],"facets":[{"links":[${
            values.joinToString(",") { (v, n) -> """{"rel":"facet","value":"$v","properties":{"numberOfItems":$n}}""" }
        }]}]}"""

    private fun page(vararg books: String) =
        """{"content":[${books.joinToString(",")}],"page":{"number":0,"size":100,"totalElements":${books.size}}}"""

    private fun first(id: Int, series: String, vararg ids: Int) =
        """{"id":$id,"metadata":{"title":"T$id","seriesName":"$series","authors":["A$id"]},"primaryFile":{"id":1,"bookType":"AUDIOBOOK"},"seriesBookIds":[${ids.joinToString(",")}]}"""

    /** Three series; only the one added to longest ago was ever read. */
    private fun threeSeries(url: HttpUrl): String? = when {
        url.encodedPath.endsWith("/facets/series") && url.queryParameterValues("facet").contains("read_status:READ") -> facet("old" to 2)
        url.encodedPath.endsWith("/facets/series") && url.queryParameter("page") == "0" -> facet("Big" to 9, "Old" to 3, next = true)
        url.encodedPath.endsWith("/facets/series") -> facet("New" to 1)
        url.queryParameter("collapse_series") == "true" -> page(first(1, "Old", 1, 2, 3), first(4, "Big", 4, 12), first(20, "New", 20))
        url.queryParameter("sort") == "-lastReadTime" -> page(
            """{"id":2,"metadata":{"seriesName":"Old"},"lastReadTime":"2026-12-10T00:00:00Z"}""",
            """{"id":20,"metadata":{"seriesName":"New"}}""",
        )
        else -> null
    }

    @Test
    fun `the last read series comes first and the rest newest first`() = runBlocking {
        answer = ::threeSeries
        val series = client.allSeries()
        assertEquals(listOf("Old", "New", "Big"), series.map { it.seriesName })
        val old = series.first()
        assertEquals(3, old.bookCount)
        assertEquals(2, old.booksRead)
        assertEquals(listOf("A1"), old.authors)
        assertEquals(1L, old.coverBooks.single().bookId)
        assertEquals("AUDIOBOOK", old.coverBooks.single().primaryFileType)
        assertTrue(requests.none { "/app/" in it.encodedPath })
    }

    @Test
    fun `the series list comes without a reading history`() = runBlocking {
        answer = { url -> if (url.queryParameter("sort") == "-lastReadTime") null else threeSeries(url) }
        assertEquals(listOf("New", "Old", "Big").sorted(), client.allSeries().map { it.seriesName }.sorted())
        assertEquals("New", client.allSeries().first().seriesName)
    }

    @Test
    fun `an older server's series are put in the same order`() = runBlocking {
        version = "v3.5.0"
        answer = { url ->
            when {
                url.encodedPath.endsWith("/app/series") ->
                    """{"content":[{"seriesName":"New","bookCount":1},{"seriesName":"Old","bookCount":3}],"totalElements":2}"""
                url.encodedPath.endsWith("/app/books") ->
                    """{"content":[{"id":2,"seriesName":"Old","lastReadTime":"2026-12-10T00:00:00Z"}],"totalElements":1}"""
                else -> null
            }
        }
        assertEquals(listOf("Old", "New"), client.allSeries().map { it.seriesName })
    }

    @Test
    fun `names are asked for in requests a proxy accepts`() {
        val short = (1..250).map { "S$it" }
        assertEquals(listOf(100, 100, 50), requestSizedGroups(short).map { it.size })
        val long = (1..40).map { "とても長いシリーズの名前".repeat(3) + it }
        val groups = requestSizedGroups(long)
        assertEquals(long, groups.flatten())
        assertTrue(groups.all { g -> g.sumOf { URLEncoder.encode("&facet=series:$it", "UTF-8").length } <= 4_000 })
        assertEquals(emptyList<List<String>>(), requestSizedGroups(emptyList()))
    }

    @Test
    fun `authors, shelves and filters`() = runBlocking {
        answer = { url ->
            when (url.encodedPath) {
                "/api/v1/authors/page" -> """{"content":[{"id":4,"name":"Doe, Jane","bookCount":2,"hasPhoto":true}],"page":{"totalElements":1}}"""
                "/api/v1/authors/4" -> """{"id":4,"name":"Doe, Jane","description":"D","nameLocked":false}"""
                "/api/v1/shelves" -> """[{"id":3,"name":"My Shelf","bookCount":3}]"""
                "/api/magic-shelves" -> """[{"id":1,"name":"Magic","isPublic":true,"filterJson":"{}"}]"""
                "/api/v1/books/facets/file_type" -> facet("EPUB" to 10)
                "/api/v1/books/facets/read_status" -> facet("UNSET" to 5, "READ" to 3)
                else -> null
            }
        }
        val author = client.allAuthors().single()
        assertTrue(author.hasPhoto)
        assertEquals(2, author.bookCount)
        assertEquals("D", client.author(4).description)
        assertEquals("My Shelf", client.shelves().single().name)
        assertEquals("Magic", client.magicShelves().single().name)
        val options = client.filterOptions(2)
        assertEquals(listOf("EPUB" to 10), options.fileTypes.map { it.name to it.count })
        assertEquals(listOf("UNSET" to 5, "READ" to 3), options.readStatuses.map { it.name to it.count })
        assertTrue(requests.filter { "facets" in it.encodedPath }.all { it.queryParameterValues("facet") == listOf("library:2", "") })
    }

    @Test
    fun `an older server still gets app requests`() = runBlocking {
        version = "v3.5.0"
        answer = { url -> if (url.encodedPath.contains("shelves")) "[]" else """{"id":1,"name":"N"}""" }
        client.author(1)
        client.shelves()
        client.magicShelves()
        client.filterOptions(1)
        assertEquals(
            listOf("authors/1", "shelves", "shelves/magic", "filter-options"),
            requests.map { it.encodedPath.removePrefix("/api/v1/app/") },
        )
    }
}
