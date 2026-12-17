package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.PageResponse
import com.schmitzkr.grimreader.core.model.Series
import com.schmitzkr.grimreader.core.model.parseServerInstant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The most the `/app` lists send per page; asking for more gets this many, without a word. */
const val APP_PAGE_SIZE = 50

/** The server's name for a book without a read status. */
internal const val UNSET_STATUS = "UNSET"

/** Bounds a list at 20,000 items. */
private const val MAX_PAGES = 400
private const val PARALLEL_PAGES = 4

/** A shorter list is complete so soon that showing its start first would only make it jump. */
private const val PAGES_WORTH_A_PREVIEW = 5

private typealias Fetch<T> = suspend (page: Int) -> PageResponse<T>

/**
 * Every item of a paged `/app` list, each once.
 *
 * Following the pages of the order the user [asked] for is not enough. The
 * server breaks ties differently on every request, so books added in the
 * same second, as an import adds them, move between pages: some come twice
 * and others never. A list longer than a page is therefore read in each of
 * [walks] until none is missing, the steadiest first, and put in [order]
 * here. [asked] must be among them. A walk reporting another total is not
 * the same list (an older server ignoring a filter, say) and is skipped.
 *
 * [onFirstPage] gets the start of a long list while the rest is fetched.
 */
internal suspend fun <T> completeList(
    id: (T) -> Any,
    order: Comparator<T>,
    asked: Fetch<T>,
    walks: List<Fetch<T>>,
    onFirstPage: (List<T>) -> Unit = {},
): List<T> {
    val head = asked(0)
    val total = head.totalElements
    if (head.content.isEmpty() || head.content.size >= total) return head.content.distinctBy(id)
    val pageSize = head.content.size
    val pages = ((total + pageSize - 1) / pageSize).coerceAtMost(MAX_PAGES.toLong()).toInt()
    if (pages > PAGES_WORTH_A_PREVIEW) onFirstPage(head.content.distinctBy(id))

    val found = LinkedHashMap<Any, T>()
    var inAskedOrder = false
    for (walk in walks) {
        val first = if (walk === asked) head else walk(0)
        if (first.totalElements != total) continue
        inAskedOrder = walk === asked && found.isEmpty()
        val rest = coroutineScope {
            val slots = Semaphore(PARALLEL_PAGES)
            (1 until pages).map { page -> async { slots.withPermit { walk(page).content } } }.awaitAll()
        }
        (first.content + rest.flatten()).forEach { found.putIfAbsent(id(it), it) }
        if (found.size >= total) break
    }
    return if (inAskedOrder) found.values.toList() else found.values.sortedWith(order)
}

/**
 * Every item of a list whose order holds from one request to the next, as
 * `/books/page` keeps it by settling ties by id: its pages fit together.
 */
internal suspend fun <T> completeSteadyList(
    id: (T) -> Any,
    fetch: Fetch<T>,
    onFirstPage: (List<T>) -> Unit = {},
): List<T> = completeList(id, compareBy { 0 }, fetch, listOf(fetch), onFirstPage)

/** The order the server gives for [sort] and [dir], whose own default is the newest first. */
internal fun bookOrder(sort: String?, dir: String?): Comparator<Book> {
    val ascending: Comparator<Book> = when (sort) {
        "title" -> compareBy { it.title.lowercase() }
        "series" -> compareBy({ it.seriesName?.lowercase() }, { it.seriesNumber })
        else -> compareBy { it.addedInstant }
    }
    return if (dir == "asc") ascending else ascending.reversed()
}

internal val seriesBookOrder: Comparator<Book> = compareBy({ it.seriesNumber }, { it.title.lowercase() })

internal val newestSeriesFirst: Comparator<Series> =
    compareByDescending { series -> series.latestAddedOn?.let { parseServerInstant(it) } }

/**
 * [series] with the last read first, going by the latest time one of [read]
 * was opened. Those never opened follow in the order they came.
 */
internal fun lastReadFirst(series: List<Series>, read: List<Book>): List<Series> {
    val opened = read.filter { !it.seriesName.isNullOrBlank() && it.lastReadInstant != null }
        .groupBy { seriesKey(it.seriesName!!) }
        .mapValues { (_, books) -> books.maxOf { it.lastReadInstant!! } }
    return series.sortedWith(compareByDescending { opened[seriesKey(it.seriesName)] })
}
