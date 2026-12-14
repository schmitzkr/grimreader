package com.schmitzkr.grimreader.data

/**
 * The comic reader's remembered options. Each is kept on the device at up
 * to two levels: for one book, and for every book of its series. A book's
 * own value wins over its series', and with neither the option is off.
 */
enum class ComicOption(internal val key: String) {
    RTL("rtl"),
    WEBTOON("webtoon"),
}

/** A comic's options as they apply, and whether they are kept for its series rather than the book alone. */
data class ComicOptions(
    val values: Map<ComicOption, Boolean>,
    val perSeries: Boolean,
) {
    operator fun get(option: ComicOption): Boolean = values[option] ?: false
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
 * Resolves the options from what is stored. [book] and [series] hold the
 * values set at each level (absent when never set). Options count as kept
 * per series while a series exists and the book has none of its own --
 * so a book opened for the first time follows, and sets, its series.
 */
fun resolveComicOptions(
    book: Map<ComicOption, Boolean>,
    series: Map<ComicOption, Boolean>?,
): ComicOptions = ComicOptions(
    values = ComicOption.entries.associateWith { book[it] ?: series?.get(it) ?: false },
    perSeries = series != null && book.isEmpty(),
)
