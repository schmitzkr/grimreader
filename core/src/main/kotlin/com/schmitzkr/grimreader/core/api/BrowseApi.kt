package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.update.isNewerVersion
import com.schmitzkr.grimreader.core.update.parseVersion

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
