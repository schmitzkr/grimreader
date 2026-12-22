package com.schmitzkr.grimreader.core.comic

/**
 * The pages one screen shows, by their place in reading order: one page, or
 * [first] and the page after it. Reading right to left [first] is the right
 * one, but which side it lands on is the layout's business, not this.
 */
data class Spread(val first: Int, val second: Int? = null) {
    /** The furthest page on screen: what "read up to here" saves. */
    val last: Int get() = second ?: first
    operator fun contains(page: Int): Boolean = page == first || page == second
}

/**
 * A page wider than it is tall: a two-page spread already drawn as one
 * image, which shows alone so it is not shrunk to half a screen.
 */
const val WIDE_PAGE_RATIO = 1.0f

/** Every page alone: the one-page reader. */
fun singlePages(count: Int): List<Spread> = List(count.coerceAtLeast(0)) { Spread(it) }

/**
 * Pairs [count] pages for a two-page screen. [ratios] are width / height by
 * reading-order index; a page missing from them counts as an ordinary
 * portrait page. A wide page always shows alone, and so does a page left
 * without a partner because the next is wide or there is no next. With
 * [coverAlone] the first page shows alone, as printed books open: the
 * switch also fixes a book whose pairs come out one page off.
 */
fun pairPages(count: Int, ratios: Map<Int, Float>, coverAlone: Boolean = true): List<Spread> {
    fun wide(i: Int) = (ratios[i] ?: 0f) > WIDE_PAGE_RATIO
    val out = ArrayList<Spread>(count / 2 + 2)
    var i = 0
    if (coverAlone && count > 0) {
        out += Spread(0)
        i = 1
    }
    while (i < count) {
        if (!wide(i) && i + 1 < count && !wide(i + 1)) {
            out += Spread(i, i + 1)
            i += 2
        } else {
            out += Spread(i)
            i += 1
        }
    }
    return out
}

/** The index of the spread showing [page]; out-of-range pages go to the nearest end. */
fun List<Spread>.indexOfPage(page: Int): Int {
    if (isEmpty()) return 0
    // Spreads cover the pages in order without gaps, so the first one reaching the page holds it.
    var lo = 0
    var hi = lastIndex
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].last < page) lo = mid + 1 else hi = mid
    }
    return lo
}
