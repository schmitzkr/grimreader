package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException

/** The `recommendations.json` files are real answers from servers of each version holding generated books. */
class RecommendationsTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient

    @Before
    fun setUp() {
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(body: String) =
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))

    private fun saved(version: String): String =
        checkNotNull(javaClass.getResource("/grimmory-$version/recommendations.json")).readText()

    @Test
    fun `a plain list keeps the server's order`() = runBlocking {
        answer(saved("3.6.0"))
        val books = client.recommendedBooks(17, 12)
        assertEquals(listOf(15L, 2L, 11L, 18L), books.map { it.id })
        assertEquals("Plain Fb2", books.first().title)
        assertEquals(listOf("Fb Author"), books.first().authors)
        assertEquals("FB2", books.first().primaryFileType)
    }

    @Test
    fun `an older server's scored books are put closest first`() = runBlocking {
        answer(saved("3.5.0"))
        val books = client.recommendedBooks(19, 12)
        assertEquals(listOf(4L, 13L, 3L, 17L, 2L, 18L), books.map { it.id })
        val pdf = books[1]
        assertEquals("Plain Pdf", pdf.title)
        assertEquals(listOf("Pdf Author"), pdf.authors)
        assertEquals("PDF", pdf.primaryFileType)
    }

    @Test
    fun `the server's maximum is asked for and the closest few kept`() = runBlocking {
        answer((1..25).joinToString(",", "[", "]") { """{"book":{"id":$it},"similarityScore":0.$it}""" })
        assertEquals(listOf(9L, 8L, 7L), client.recommendedBooks(40, 3).map { it.id })
        assertEquals("/api/v1/books/40/recommendations?limit=25", server.takeRequest().path)
    }

    @Test
    fun `a book sent twice is listed once`() = runBlocking {
        answer("""[{"id":1},{"id":2},{"id":1}]""")
        assertEquals(listOf(1L, 2L), client.recommendedBooks(40, 12).map { it.id })
    }

    @Test
    fun `nothing similar is an empty list and a refusal is thrown`() {
        answer("[]")
        assertEquals(emptyList<Long>(), runBlocking { client.recommendedBooks(40, 12).map { it.id } })
        server.enqueue(MockResponse().setResponseCode(404))
        assertThrows(HttpException::class.java) { runBlocking { client.recommendedBooks(40, 12) } }
    }
}
