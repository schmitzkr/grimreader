package com.schmitzkr.grimreader.core.stats

import kotlinx.serialization.Serializable
import com.schmitzkr.grimreader.core.model.parseServerInstant
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

// ── Server shapes ────────────────────────────────────────────────────────

@Serializable
data class ReadingStreak(
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    val totalReadingDays: Int = 0,
    val last52Weeks: List<StreakDay> = emptyList(),
)

@Serializable
data class StreakDay(
    /** `yyyy-MM-dd`. */
    val date: String,
    val active: Boolean = false,
)

/** One book's sessions in a week, from `user-stats/reading/timeline`. */
@Serializable
data class WeekTimelineEntry(
    val bookId: Long,
    val bookTitle: String? = null,
    val bookType: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val totalSessions: Long = 0,
    val totalDurationSeconds: Long = 0,
) {
    val isListening: Boolean get() = bookType == "AUDIOBOOK"
}

@Serializable
data class ListeningCompletion(
    val totalAudiobooks: Int = 0,
    val completed: Int = 0,
    val inProgressCount: Int = 0,
    val inProgress: List<AudiobookCompletionEntry> = emptyList(),
)

@Serializable
data class AudiobookCompletionEntry(
    val bookId: Long,
    val title: String? = null,
    val progressPercent: Double? = null,
    val totalDurationSeconds: Long? = null,
    val listenedDurationSeconds: Long? = null,
)

/** One day with listening, from `user-stats/listening/heatmap/monthly`. */
@Serializable
data class ListeningDay(
    val date: String,
    val sessions: Long = 0,
    val durationMinutes: Long = 0,
)

/** `GET /stats/reading/days`: the days of one year with a session, and the streaks of all time. */
@Serializable
data class StatsDays(val rows: List<StatsDay> = emptyList(), val streaks: StatsStreaks = StatsStreaks())

@Serializable
data class StatsDay(
    /** `yyyy-MM-dd`. */
    val day: String,
    val sessions: Long = 0,
)

@Serializable
data class StatsStreaks(val current: Int = 0, val longest: Int = 0, val readingDays: Int = 0)

/** `GET /stats/reading/week`: every session that touches the week, the earliest first. */
@Serializable
data class StatsWeek(
    val rows: List<StatsSession> = emptyList(),
    /** The server sends 200 at most; the latest are the ones left out. */
    val truncated: Boolean = false,
)

@Serializable
data class StatsSession(
    val bookId: Long,
    val title: String? = null,
    val format: String? = null,
    val start: String? = null,
    val end: String? = null,
) {
    val startInstant: Instant? get() = start?.let(::parseServerInstant)

    val seconds: Long
        get() {
            val from = startInstant ?: return 0
            val to = end?.let(::parseServerInstant) ?: return 0
            return Duration.between(from, to).seconds.coerceAtLeast(0)
        }
}

/** What the stats screen shows, whichever API it came from. */
data class ReadingStats(
    val week: WeekTotals,
    val weekBooks: List<WeekTimelineEntry>,
    val streak: ReadingStreak,
    val completion: ListeningCompletion,
    val lastSeven: List<Pair<LocalDate, Long>>,
    val monthMinutes: Long,
    /** The server held back some sessions, so the times are too low. */
    val partial: Boolean = false,
)

// ── Maths the screen needs ───────────────────────────────────────────────

/** The Mondays of the weeks that cover [today]'s month so far and the last seven days, this week's last. */
fun statsWeeks(today: LocalDate): List<LocalDate> {
    val monday = TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)
    val first = minOf(today.withDayOfMonth(1), today.minusDays(6)).with(monday)
    return generateSequence(first) { it.plusWeeks(1) }.takeWhile { it <= today }.toList()
}

/** `2026-W51`, numbered by the year that holds most of the week. */
fun isoWeekName(date: LocalDate): String =
    "%04d-W%02d".format(Locale.ROOT, date.get(IsoFields.WEEK_BASED_YEAR), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))

/** [sessions] added up for each book and format. */
fun weekEntries(sessions: List<StatsSession>): List<WeekTimelineEntry> =
    sessions.groupBy { it.bookId to it.format }.map { (key, rows) ->
        WeekTimelineEntry(
            bookId = key.first,
            bookTitle = rows.first().title,
            bookType = key.second,
            totalSessions = rows.size.toLong(),
            totalDurationSeconds = rows.sumOf { it.seconds },
        )
    }

/** The audiobook [sessions] added up for each day of [zone], by the day they started. */
fun listeningDays(sessions: List<StatsSession>, zone: ZoneId): List<ListeningDay> =
    sessions.filter { it.format == "AUDIOBOOK" && it.startInstant != null }
        .groupBy { it.startInstant!!.atZone(zone).toLocalDate() }
        .map { (day, rows) -> ListeningDay(day.toString(), rows.size.toLong(), rows.sumOf { it.seconds } / 60) }

/** [streaks] with each of the 365 days ending [today], active when among [days]. */
fun pastYear(streaks: StatsStreaks, days: List<StatsDay>, today: LocalDate): ReadingStreak {
    val active = days.filter { it.sessions > 0 }.mapTo(HashSet()) { it.day }
    return ReadingStreak(
        currentStreak = streaks.current,
        longestStreak = streaks.longest,
        totalReadingDays = streaks.readingDays,
        last52Weeks = (364L downTo 0L).map { today.minusDays(it).toString() }.map { StreakDay(it, it in active) },
    )
}

/**
 * The `year` and `week` the timeline endpoint wants for the week holding
 * [date]. The server builds the week from `Jan 1 with weekOfYear = week`,
 * so this is the ISO week-of-year (0 for the first days of a year whose
 * first week is short), not the week-based year's number.
 */
fun timelineWeekOf(date: LocalDate): Pair<Int, Int> =
    date.year to date.get(WeekFields.ISO.weekOfYear())

data class WeekTotals(val listeningSeconds: Long, val readingSeconds: Long)

fun weekTotals(entries: List<WeekTimelineEntry>): WeekTotals = WeekTotals(
    listeningSeconds = entries.filter { it.isListening }.sumOf { it.totalDurationSeconds },
    readingSeconds = entries.filterNot { it.isListening }.sumOf { it.totalDurationSeconds },
)

/** The seven days ending [today], each with its listening minutes (0 when none). */
fun lastSevenDays(days: List<ListeningDay>, today: LocalDate): List<Pair<LocalDate, Long>> {
    val byDate = days.groupBy { it.date }.mapValues { (_, v) -> v.sumOf { it.durationMinutes } }
    return (6 downTo 0).map { back ->
        val d = today.minusDays(back.toLong())
        d to (byDate[d.toString()] ?: 0L)
    }
}

/** Listening minutes in [today]'s month. */
fun monthMinutes(days: List<ListeningDay>, today: LocalDate): Long {
    val prefix = "%04d-%02d-".format(today.year, today.monthValue)
    return days.filter { it.date.startsWith(prefix) }.sumOf { it.durationMinutes }
}

/**
 * The past-year grid as columns of seven, Monday first, oldest column on
 * the left. Days before the first Monday are padded with null so every
 * column lines up.
 */
fun streakColumns(days: List<StreakDay>): List<List<StreakDay?>> {
    // Tolerate `2026-10-08T00:00:00`-style dates and skip any that do not parse.
    val byDay = sortedMapOf<LocalDate, StreakDay>()
    days.forEach { d ->
        parseServerInstant(d.date)?.atZone(ZoneOffset.UTC)?.toLocalDate()?.let { byDay[it] = d }
    }
    if (byDay.isEmpty()) return emptyList()
    val first = byDay.firstKey()
    val last = byDay.lastKey()
    // Walk the full range so a day the server omitted keeps its weekday row.
    val grid = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }
        .map { date -> byDay[date] ?: StreakDay(date.toString(), false) }.toList()
    val padded: List<StreakDay?> = List(first.dayOfWeek.value - 1) { null } + grid // Monday = 1
    return padded.chunked(7).map { col -> if (col.size < 7) col + List(7 - col.size) { null } else col }
}
