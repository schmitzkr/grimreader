package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.epubProgressBody
import com.schmitzkr.grimreader.core.api.parseEpubProgress
import com.schmitzkr.grimreader.core.api.parseProgressPercentage
import com.schmitzkr.grimreader.core.model.EpubProgress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException

/** An ebook's place after a Kobo sync. The answers are a 3.6.0 server's, cut to the fields read here. */
class EpubPlaceTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient

    private val afterKobo = """{"readProgress":33.0,"readStatus":"READING","lastReadTime":"2026-12-17T17:25:11Z"}"""
    private val book = """{"id":141,"epubProgress":{"cfi":null,"href":"OEBPS/text/chapter three.xhtml",""" +
        """"contentSourceProgressPercent":50.0,"percentage":33.0,"ttsPositionCfi":null},"koboProgress":{"percentage":33.0}}"""

    @Before
    fun setUp() {
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun parsed(body: String): JsonObject = client.json.parseToJsonElement(body).jsonObject

    private fun answer(body: String, status: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body))

    @Test
    fun `a place without a CFI is read from the book`() = runBlocking {
        answer(book)
        val body = client.withEpubPlace(141, parsed(afterKobo))
        assertEquals("/api/v1/books/141", server.takeRequest().path)
        assertEquals(
            EpubProgress(null, 33.0, "OEBPS/text/chapter three.xhtml", 50.0),
            parseEpubProgress(body, client.json),
        )
        // What is remembered for offline use still gives the book page its percentage.
        assertEquals(33.0, parseProgressPercentage("epub", body, client.json)!!, 0.001)
    }

    @Test
    fun `a CFI or an unread book needs no second request`() = runBlocking {
        val exact = parsed("""{"readProgress":8.0,"epubProgress":{"cfi":"epubcfi(/6/4!/4/62/1:0)","percentage":8.0}}""")
        assertEquals(exact, client.withEpubPlace(1, exact))
        for (unread in listOf("{}", """{"readStatus":"UNREAD"}""", """{"readProgress":0.0}""")) {
            assertNull(parseEpubProgress(client.withEpubPlace(1, parsed(unread)), client.json))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `progress in another format is not an ebook place`() = runBlocking {
        answer("""{"id":5,"pdfProgress":{"page":3,"percentage":30.0}}""")
        assertNull(parseEpubProgress(client.withEpubPlace(5, parsed("""{"readProgress":30.0}""")), client.json))
    }

    @Test
    fun `a failed second request is not taken for an unread book`() {
        answer("""{"status":500,"message":"no"}""", status = 500)
        assertThrows(HttpException::class.java) { runBlocking { client.withEpubPlace(141, parsed(afterKobo)) } }
    }

    @Test
    fun `a save names only the exact place`() {
        val body = epubProgressBody(EpubProgress("epubcfi(/6/4)", 8.0), bookFileId = 2, client.json)
        assertEquals(setOf("cfi", "percentage"), body["epubProgress"]!!.jsonObject.keys)
    }
}
