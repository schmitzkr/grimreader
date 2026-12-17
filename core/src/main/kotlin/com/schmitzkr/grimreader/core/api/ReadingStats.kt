package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.stats.AudiobookCompletionEntry
import com.schmitzkr.grimreader.core.stats.ListeningCompletion
import com.schmitzkr.grimreader.core.stats.ReadingStats
import com.schmitzkr.grimreader.core.stats.StatsSession
import com.schmitzkr.grimreader.core.stats.isoWeekName
import com.schmitzkr.grimreader.core.stats.lastSevenDays
import com.schmitzkr.grimreader.core.stats.listeningDays
import com.schmitzkr.grimreader.core.stats.monthMinutes
import com.schmitzkr.grimreader.core.stats.pastYear
import com.schmitzkr.grimreader.core.stats.statsWeeks
import com.schmitzkr.grimreader.core.stats.timelineWeekOf
import com.schmitzkr.grimreader.core.stats.weekEntries
import com.schmitzkr.grimreader.core.stats.weekTotals
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Everything the stats screen shows, loaded in parallel. Days and weeks are
 * those of [zone] from 3.6.0 on; older servers cannot be told one. Throws
 * an `HttpException` with 403 for an account without the stats permission.
 */
suspend fun GrimmoryClient.readingStats(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): ReadingStats =
    if (usesBrowseApi()) supportedStats(now.atZone(zone).toLocalDate(), zone)
    else userStats(now.atZone(ZoneOffset.UTC).toLocalDate())

private suspend fun GrimmoryClient.supportedStats(today: LocalDate, zone: ZoneId): ReadingStats = coroutineScope {
    val weeks = statsWeeks(today).map { monday -> async { monday to api.statsWeek(isoWeekName(monday), zone.id) } }
    val thisYear = async { api.statsDays(today.year, zone.id) }
    val lastYear = async { api.statsDays(today.year - 1, zone.id) }
    val completion = async { audiobookCompletion() }

    val answers = weeks.awaitAll()
    // A session across midnight on Sunday is in both weeks' answers; it belongs to the one it started in.
    val sessions = answers.flatMap { (monday, week) ->
        week.rows.filter { row -> row.startDay(zone)?.let { it >= monday && it < monday.plusWeeks(1) } == true }
    }
    val monday = answers.last().first
    val entries = weekEntries(sessions.filter { it.startDay(zone)!! >= monday })
    val listening = listeningDays(sessions, zone)
    val current = thisYear.await()
    ReadingStats(
        week = weekTotals(entries),
        weekBooks = entries.sortedByDescending { it.totalDurationSeconds },
        streak = pastYear(current.streaks, lastYear.await().rows + current.rows, today),
        completion = completion.await(),
        lastSeven = lastSevenDays(listening, today),
        monthMinutes = monthMinutes(listening, today),
        partial = answers.any { (_, week) -> week.truncated },
    )
}

/**
 * Counted over every book with an audiobook file, by its read status. The
 * list leaves out a book whose audiobook place is missing, which is one
 * last opened in its other format.
 */
private suspend fun GrimmoryClient.audiobookCompletion(): ListeningCompletion = coroutineScope {
    val audiobook = "file_type" to "AUDIOBOOK"
    val total = async { api.booksPage(facets(audiobook), size = 1).page.totalElements }
    val finished = async { api.booksPage(facets(audiobook, "read_status" to "READ"), size = 1).page.totalElements }
    val inProgress = api.booksPage(
        facets(audiobook, "read_status" to "READING", "read_status" to "RE_READING"),
        sort = "-lastReadTime",
        size = 20,
    )
    ListeningCompletion(
        totalAudiobooks = total.await().toInt(),
        completed = finished.await().toInt(),
        inProgressCount = inProgress.page.totalElements.toInt(),
        inProgress = inProgress.content.mapNotNull { book ->
            book.audiobookProgress?.percentage?.let { AudiobookCompletionEntry(book.id, book.toBook().title, it) }
        },
    )
}

/** The routes 3.6.0 deprecates. They key weeks and months to the server's clock; UTC is the best guess at it. */
private suspend fun GrimmoryClient.userStats(today: LocalDate): ReadingStats = coroutineScope {
    val (year, week) = timelineWeekOf(today)
    val timeline = async { api.weekTimeline(year, week) }
    val streak = async { api.readingStreak() }
    val completion = async { api.listeningCompletion() }
    val thisMonth = async { api.listeningDays(today.year, today.monthValue) }
    val previous = today.minusMonths(1)
    val lastMonth = async {
        if (today.dayOfMonth <= 7) api.listeningDays(previous.year, previous.monthValue) else emptyList()
    }
    val entries = timeline.await()
    val days = thisMonth.await() + lastMonth.await()
    ReadingStats(
        week = weekTotals(entries),
        weekBooks = entries.sortedByDescending { it.totalDurationSeconds },
        streak = streak.await(),
        completion = completion.await(),
        lastSeven = lastSevenDays(days, today),
        monthMinutes = monthMinutes(days, today),
    )
}

private fun StatsSession.startDay(zone: ZoneId): LocalDate? = startInstant?.atZone(zone)?.toLocalDate()
