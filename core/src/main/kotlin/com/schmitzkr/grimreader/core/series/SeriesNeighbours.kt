package com.schmitzkr.grimreader.core.series

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.PageFormat

/** The books either side of one in its series; null on a side with none to offer. */
data class SeriesNeighbours(val previous: Book? = null, val next: Book? = null)

/**
 * A book the comic reader opens: a comic by its primary file or, where the
 * book's files are known (detail only), by any of them.
 */
val Book.isComic: Boolean
    get() = primaryFileType == PageFormat.CBX.bookType || fileIdFor(PageFormat.CBX) != null

/**
 * The comics either side of [current] in its series, for the comic reader's
 * previous and next buttons.
 *
 * Series numbers decide the order, so only numbered books take part: an
 * unnumbered [current] has no neighbours, and an unnumbered book is never
 * one. The neighbour on a side is at the nearest number that way; where
 * several books share that number (two editions of a volume) the comic is
 * offered, the lowest id among several. When no book at that number is a
 * comic there is no neighbour on that side -- the next comic further on is
 * not skipped to. Books sharing the current number are other editions of
 * this one and are neither. A series lives in one library, so books of the
 * same name in another library are left out.
 */
fun seriesNeighbours(current: Book, seriesBooks: Iterable<Book>): SeriesNeighbours {
    val number = current.seriesNumber ?: return SeriesNeighbours()
    val name = current.seriesName.seriesKey() ?: return SeriesNeighbours()
    val peers = seriesBooks.filter { b ->
        b.id != current.id &&
            b.seriesNumber != null &&
            b.seriesName.seriesKey() == name &&
            (current.libraryId == null || b.libraryId == null || b.libraryId == current.libraryId)
    }
    fun comicAt(n: Double?): Book? =
        n?.let { at -> peers.filter { it.seriesNumber == at && it.isComic }.minByOrNull { it.id } }
    val numbers = peers.mapNotNull { it.seriesNumber }
    return SeriesNeighbours(
        previous = comicAt(numbers.filter { it < number }.maxOrNull()),
        next = comicAt(numbers.filter { it > number }.minOrNull()),
    )
}

private fun String?.seriesKey(): String? = this?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
