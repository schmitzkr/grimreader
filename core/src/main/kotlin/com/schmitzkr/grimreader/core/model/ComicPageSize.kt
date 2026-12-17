package com.schmitzkr.grimreader.core.model

import kotlinx.serialization.Serializable

/** A comic page's size in pixels. The server answers 0 by 0 for a page it could not measure. */
@Serializable
data class ComicPageSize(
    val pageNumber: Int,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Width / height of each measured page, keyed by its place in [pageNumbers]
 * (the reading order). Pages without a usable size are left out.
 */
fun pageRatios(pageNumbers: List<Int>, sizes: List<ComicPageSize>): Map<Int, Float> {
    val byNumber = sizes.filter { it.width > 0 && it.height > 0 }.associateBy { it.pageNumber }
    return buildMap {
        pageNumbers.forEachIndexed { index, number ->
            byNumber[number]?.let { put(index, it.width.toFloat() / it.height) }
        }
    }
}
