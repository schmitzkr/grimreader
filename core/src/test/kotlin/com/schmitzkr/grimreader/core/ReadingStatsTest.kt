package com.schmitzkr.grimreader.core

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import com.schmitzkr.grimreader.core.api.readingStats
import com.schmitzkr.grimreader.core.stats.isoWeekName
import com.schmitzkr.grimreader.core.stats.statsWeeks
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

/** The stats screen uses `/stats/reading` and `/books` on 3.6.0, and `/user-stats` before it. */
class ReadingStatsTest {
    private val store = object : SessionStore {
        override fun current(): Session? = Session("token", "refresh", null)
        override fun replace(session: Session?) = Unit
    }
    private val server = MockWebServer()
    private lateinit var client: GrimmoryClient
    private val requests = CopyOnWriteArrayList<HttpUrl>()
    private var version = "v3.6.0"
    private var answer: (HttpUrl) -> String? = { null }
    private val newYork = ZoneId.of("America/New_York")

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath.endsWith("/healthcheck")) return json("""{"data":{"version":"$version"}}""")
                requests += url
                return answer(url)?.let(::json) ?: MockResponse().setResponseCode(403)
            }
        }
        server.start()
        client = GrimmoryClient(server.url("/").toString(), store)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun row(book: Int, format: String, start: String, end: String) =
        """{"bookId":$book,"title":"B$book","format":"$format","start":"$start","end":"$end"}"""

    private fun supported(weeks: Map<String, List<String>>, truncated: String? = null): (HttpUrl) -> String? = { url ->
        val facet = url.queryParameterValues("facet")
        when {
            url.encodedPath.endsWith("/stats/reading/week") -> {
                val week = url.queryParameter("week")!!
                """{"rows":[${weeks[week].orEmpty().joinToString(",")}],"truncated":${week == truncated}}"""
            }
            url.encodedPath.endsWith("/stats/reading/days") ->
                if (url.queryParameter("year") == "2026") """{"rows":[{"day":"2026-12-16","sessions":2}],"streaks":{"current":1,"longest":4,"readingDays":9}}"""
                else """{"rows":[{"day":"2025-12-20","sessions":1},{"day":"2025-01-01","sessions":1}],"streaks":{"current":1,"longest":4,"readingDays":9}}"""
            "read_status:READ" in facet -> """{"content":[],"page":{"totalElements":12}}"""
            "read_status:READING" in facet -> """{"content":[
                {"id":7,"metadata":{"title":"Heard"},"audiobookProgress":{"percentage":41.5}},
                {"id":8,"metadata":{"title":"Last read as an ebook"},"epubProgress":{"percentage":9.0}}],"page":{"totalElements":2}}"""
            url.encodedPath.endsWith("/books/page") -> """{"content":[],"page":{"totalElements":30}}"""
            else -> null
        }
    }

    @Test
    fun `sessions are added up in the reader's own days and weeks`() = runBlocking {
        // 03:30 UTC on Thursday the 17th is still Wednesday in New York.
        val now = Instant.parse("2026-12-17T03:30:00Z")
        val acrossSunday = row(1, "AUDIOBOOK", "2026-12-14T04:50:00Z", "2026-12-14T05:20:00Z") // starts Sunday 23:50
        answer = supported(
            mapOf(
                "2026-W50" to listOf(acrossSunday),
                "2026-W51" to listOf(
                    acrossSunday,
                    row(1, "AUDIOBOOK", "2026-12-17T02:00:00Z", "2026-12-17T02:45:00Z"),
                    row(1, "AUDIOBOOK", "2026-12-15T15:00:00Z", "2026-12-15T15:15:00Z"),
                    row(1, "EPUB", "2026-12-15T16:00:00Z", "2026-12-15T16:10:00Z"),
                ),
            ),
        )
        val stats = client.readingStats(now, newYork)
        assertEquals(3600L, stats.week.listeningSeconds)
        assertEquals(600L, stats.week.readingSeconds)
        assertEquals(listOf(2L, 1L), stats.weekBooks.map { it.totalSessions })
        assertEquals(
            listOf("2026-12-13" to 30L, "2026-12-15" to 15L, "2026-12-16" to 45L),
            stats.lastSeven.filter { it.second > 0 }.map { it.first.toString() to it.second },
        )
        assertEquals(LocalDate.of(2026, 12, 16), stats.lastSeven.last().first)
        assertEquals(90L, stats.monthMinutes)
        assertFalse(stats.partial)
        assertTrue(requests.none { "user-stats" in it.encodedPath || "/app/" in it.encodedPath })
        assertTrue(requests.filter { "/stats/" in it.encodedPath }.all { it.queryParameter("tz") == "America/New_York" })
    }

    @Test
    fun `the past year joins both years and the counts follow read status`() = runBlocking {
        answer = supported(emptyMap(), truncated = "2026-W49")
        val stats = client.readingStats(Instant.parse("2026-12-17T12:00:00Z"), newYork)
        assertEquals(365, stats.streak.last52Weeks.size)
        assertEquals("2025-12-18", stats.streak.last52Weeks.first().date)
        assertEquals(listOf("2025-12-20", "2026-12-16"), stats.streak.last52Weeks.filter { it.active }.map { it.date })
        assertEquals(Triple(1, 4, 9), stats.streak.run { Triple(currentStreak, longestStreak, totalReadingDays) })
        assertEquals(Triple(30, 12, 2), stats.completion.run { Triple(totalAudiobooks, completed, inProgressCount) })
        assertEquals(listOf("Heard" to 41.5), stats.completion.inProgress.map { it.title to it.progressPercent })
        assertTrue(stats.partial)
    }

    @Test
    fun `a missing permission is still a 403`() = runBlocking {
        answer = { url -> if (url.encodedPath.endsWith("/books/page")) """{"content":[]}""" else null }
        try {
            client.readingStats()
            fail("expected a 403")
        } catch (e: HttpException) {
            assertEquals(403, e.code())
        }
    }

    @Test
    fun `an older server keeps the user-stats routes`() = runBlocking {
        version = "v3.5.0"
        answer = { url ->
            when {
                url.encodedPath.endsWith("/reading/timeline") -> """[{"bookId":1,"bookType":"AUDIOBOOK","totalSessions":1,"totalDurationSeconds":60}]"""
                url.encodedPath.endsWith("/listening/heatmap/monthly") -> """[{"date":"2026-12-02","sessions":1,"durationMinutes":5}]"""
                url.encodedPath.endsWith("/listening/completion") -> """{"totalAudiobooks":3}"""
                url.encodedPath.endsWith("/reading/streak") -> """{"currentStreak":2}"""
                else -> null
            }
        }
        val stats = client.readingStats(Instant.parse("2026-12-17T03:30:00Z"), newYork)
        assertEquals(60L, stats.week.listeningSeconds)
        assertEquals(5L, stats.monthMinutes)
        assertEquals(3, stats.completion.totalAudiobooks)
        assertEquals(2, stats.streak.currentStreak)
        assertTrue(requests.all { "/user-stats/" in it.encodedPath })
        assertEquals(4, requests.size)
    }

    @Test
    fun `weeks cover the month so far and the last seven days`() {
        fun names(date: String) = statsWeeks(LocalDate.parse(date)).map(::isoWeekName)
        assertEquals(listOf("2026-W49", "2026-W50", "2026-W51"), names("2026-12-17"))
        assertEquals(listOf("2026-W53"), names("2027-01-03").takeLast(1))
        assertEquals(listOf("2026-W52", "2026-W53"), names("2027-01-02"))
        assertEquals(listOf("2026-W31", "2026-W32", "2026-W33", "2026-W34", "2026-W35", "2026-W36"), names("2026-08-31"))
    }
}
