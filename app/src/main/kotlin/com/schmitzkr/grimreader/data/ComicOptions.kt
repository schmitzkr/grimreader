package com.schmitzkr.grimreader.data

/** How a comic page is sized against the screen in paged mode. */
enum class ComicFit {
    /** The whole page on screen (the default). */
    SCREEN,
    /** The page's width fills the screen; a taller page scrolls down. */
    WIDTH,
    /** The page's height fills the screen; a wider page (a spread) scrolls across. */
    HEIGHT,
    /** One image pixel to one screen pixel; scrolls both ways when larger. */
    ORIGINAL,
}

/** How many pages a screen shows in paged mode. */
enum class ComicPages {
    /** One page a screen (the default). */
    ONE,
    /** Two pages side by side, as a printed book lies open. */
    TWO,
    /** Two while the screen is wider than it is tall, one otherwise. */
    AUTO,
}

/**
 * The comic reader's remembered options as they apply to one book. Each is
 * kept on the device at up to two levels -- for one book, and for every
 * book of its series -- see [resolveComicOptions].
 */
data class ComicOptions(
    val rtl: Boolean = false,
    val webtoon: Boolean = false,
    val fit: ComicFit = ComicFit.SCREEN,
    /** Cut each page's plain white or black border away. */
    val trim: Boolean = false,
    /** Paged mode: pages a screen shows. */
    val pages: ComicPages = ComicPages.ONE,
    /** Two-page screens: the first page shows alone, as printed books open. */
    val coverAlone: Boolean = true,
    /** Whether these are kept for the book's whole series rather than the book alone. */
    val perSeries: Boolean = false,
)

/** What one level (a book, or a series) has set; null where it never was. */
data class ComicOptionLevel(
    val rtl: Boolean? = null,
    val webtoon: Boolean? = null,
    val fit: ComicFit? = null,
    val trim: Boolean? = null,
    val pages: ComicPages? = null,
    val coverAlone: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = rtl == null && webtoon == null && fit == null && trim == null && pages == null && coverAlone == null
}

/**
 * What identifies a book's series on this device: the server gives a book
 * only a series name, so it is the name (trimmed, case-insensitive) within
 * the book's library. Null for a book in no series.
 */
fun comicSeriesKey(libraryId: Long?, seriesName: String?): String? {
    val name = seriesName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return "${libraryId ?: 0}:$name"
}

/**
 * A book's own value wins over its series', and with neither an option
 * takes its default. Options count as kept per series while a series
 * exists and the book has none of its own -- so a book opened for the
 * first time follows, and sets, its series.
 */
fun resolveComicOptions(book: ComicOptionLevel, series: ComicOptionLevel?): ComicOptions = ComicOptions(
    rtl = book.rtl ?: series?.rtl ?: false,
    webtoon = book.webtoon ?: series?.webtoon ?: false,
    fit = book.fit ?: series?.fit ?: ComicFit.SCREEN,
    trim = book.trim ?: series?.trim ?: false,
    pages = book.pages ?: series?.pages ?: ComicPages.ONE,
    coverAlone = book.coverAlone ?: series?.coverAlone ?: true,
    perSeries = series != null && book.isEmpty,
)
