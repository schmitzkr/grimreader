package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.BrowsePage
import com.schmitzkr.grimreader.core.model.PageResponse
import com.schmitzkr.grimreader.core.model.ServerBook
import com.schmitzkr.grimreader.core.update.isNewerVersion
import com.schmitzkr.grimreader.core.update.parseVersion
import java.net.URLEncoder

/** The most `/books/page` sends at once; asking for more is refused. */
const val BROWSE_PAGE_SIZE = 100

/** The first release whose `/books` API can stand in for `/app`. */
private val BROWSE_API_SINCE = listOf(3, 6, 0)

/**
 * Whether a server calling itself [version] has the paged browse API. A
 * name that is not a number (`development`, `nightly-…`) is a build newer
 * than any release; no name at all is taken for an older server.
 */
internal fun hasBrowseApi(version: String?): Boolean {
    if (version.isNullOrBlank()) return false
    val parsed = parseVersion(version) ?: return true
    return !isNewerVersion(BROWSE_API_SINCE, parsed)
}

/**
 * The `facet` values for `/books/page`, each `key:value`. The empty one at
 * the end is deliberate: the server splits a lone `facet` at its commas, so
 * a series called "Red, White and Blue" would be refused. It skips blanks.
 */
internal fun facets(vararg selections: Pair<String, Any>): List<String> =
    if (selections.isEmpty()) emptyList() else selections.map { (key, value) -> "$key:$value" } + ""

/** The `sort` for `/books/page` that gives the order `/app` has for [sort] and [dir]. */
internal fun browseSort(sort: String?, dir: String?): String {
    val keys = when (sort) {
        "title" -> listOf("title")
        "series" -> listOf("seriesName", "seriesNumber")
        else -> listOf("addedOn")
    }
    return keys.joinToString(",") { if (dir == "asc") it else "-$it" }
}

internal fun BrowsePage<ServerBook>.toPageResponse(): PageResponse<Book> =
    PageResponse(content.map { it.toBook() }, page.number, page.size, page.totalElements)

/** How a series name is compared, as the server ignores case in it. */
internal fun seriesKey(name: String): String = name.trim().lowercase()

/**
 * [names] in groups that each fit one `/books/page` request: a page's worth
 * at most, and short enough that a reverse proxy takes the URL, which many
 * cap at 8 KB.
 */
internal fun requestSizedGroups(names: List<String>, maxEncoded: Int = 4_000): List<List<String>> {
    val groups = mutableListOf<MutableList<String>>()
    var length = 0
    for (name in names) {
        val encoded = URLEncoder.encode("&facet=series:$name", "UTF-8").length
        if (groups.isEmpty() || groups.last().size == BROWSE_PAGE_SIZE || length + encoded > maxEncoded) {
            groups += mutableListOf<String>()
            length = 0
        }
        groups.last() += name
        length += encoded
    }
    return groups
}
