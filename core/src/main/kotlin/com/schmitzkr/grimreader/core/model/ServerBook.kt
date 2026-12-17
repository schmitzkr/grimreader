package com.schmitzkr.grimreader.core.model

import kotlinx.serialization.Serializable

/*
 * The shapes of Grimmory's supported `/books` API, as 3.6.0 sends them.
 * Only [toBook] leaves this file's types behind: the rest of the app keeps
 * using [Book], whichever API it came from.
 */

/** A page from `/books/page`. Unlike [PageResponse], the totals are nested under [page]. */
@Serializable
data class BrowsePage<T>(
    val content: List<T> = emptyList(),
    val page: PageInfo = PageInfo(),
)

@Serializable
data class PageInfo(
    val number: Int = 0,
    val size: Int = 0,
    val totalElements: Long = 0,
    val totalPages: Int = 0,
    /** Asks for later pages in the same order, which matters for a random sort. */
    val cursor: String? = null,
)

/** The server's full `Book`, in lists and on its own. */
@Serializable
data class ServerBook(
    val id: Long,
    val title: String? = null,
    val libraryId: Long? = null,
    val libraryName: String? = null,
    val addedOn: String? = null,
    val lastReadTime: String? = null,
    val readStatus: String? = null,
    val personalRating: Int? = null,
    val metadata: ServerBookMetadata? = null,
    /** Missing for a physical book. */
    val primaryFile: BookFile? = null,
    val alternativeFormats: List<BookFile> = emptyList(),
    val supplementaryFiles: List<BookFile> = emptyList(),
    val koreaderProgress: ServerPercentage? = null,
    val koboProgress: ServerPercentage? = null,
    val epubProgress: ServerPercentage? = null,
    val pdfProgress: ServerPercentage? = null,
    val cbxProgress: ServerPercentage? = null,
    /**
     * Missing once another file of the book was read more recently, even
     * though the server still has a position: never read that as "not started".
     */
    val audiobookProgress: ServerPercentage? = null,
    /** Only when series are collapsed: every book of the series this one stands for. */
    val seriesBookIds: List<Long>? = null,
) {
    fun toBook(): Book = Book(
        id = id,
        title = metadata?.title ?: title.orEmpty(),
        thumbnailUrl = metadata?.thumbnailUrl,
        coverUpdatedOn = metadata?.coverUpdatedOn,
        audiobookCoverUpdatedOn = metadata?.audiobookCoverUpdatedOn,
        primaryFileId = primaryFile?.id,
        authors = metadata?.authors.orEmpty(),
        seriesName = metadata?.seriesName,
        seriesNumber = metadata?.seriesNumber,
        libraryId = libraryId,
        narrator = metadata?.narrator,
        description = metadata?.description,
        subtitle = metadata?.subtitle,
        publisher = metadata?.publisher,
        publishedDate = metadata?.publishedDate,
        pageCount = metadata?.pageCount,
        language = metadata?.language,
        categories = metadata?.categories.orEmpty(),
        personalRating = personalRating,
        libraryName = libraryName,
        primaryFileType = primaryFile?.bookType,
        readProgress = readPercentage,
        readStatus = readStatus,
        addedOn = addedOn,
        lastReadTime = lastReadTime,
        // Nothing in the answer marks the primary file but its place.
        files = listOfNotNull(primaryFile?.copy(isPrimary = true)) + alternativeFormats + supplementaryFiles,
    )

    /** In the order `/app` picks one, then the audiobook's, which `/app` leaves out. */
    private val readPercentage: Double?
        get() = listOf(koreaderProgress, koboProgress, epubProgress, pdfProgress, cbxProgress, audiobookProgress)
            .firstNotNullOfOrNull { it?.percentage }
}

@Serializable
data class ServerBookMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val seriesName: String? = null,
    val seriesNumber: Double? = null,
    val narrator: String? = null,
    /** Only sent when asked for. */
    val description: String? = null,
    val publisher: String? = null,
    val publishedDate: String? = null,
    val pageCount: Int? = null,
    val language: String? = null,
    val categories: List<String> = emptyList(),
    val thumbnailUrl: String? = null,
    val coverUpdatedOn: String? = null,
    val audiobookCoverUpdatedOn: String? = null,
)

/** What every `*Progress` object has in common, 0–100. */
@Serializable
data class ServerPercentage(val percentage: Double? = null)

/** `GET /healthcheck`: the version is wrapped in `data`. */
@Serializable
data class HealthcheckResponse(val data: HealthcheckData? = null)

@Serializable
data class HealthcheckData(val version: String? = null)

/** `GET /books/facets/{name}`: one group, holding each value of the facet and how many books have it. */
@Serializable
data class FacetGroups(val links: List<FacetLink> = emptyList(), val facets: List<FacetGroup> = emptyList()) {
    val values: List<CountedOption>
        get() = facets.flatMap { it.links }.mapNotNull { link ->
            link.value?.takeIf { it.isNotBlank() }?.let { CountedOption(it, link.properties?.numberOfItems ?: 0) }
        }

    val hasNext: Boolean get() = links.any { it.rel == "next" }
}

@Serializable
data class FacetGroup(val links: List<FacetLink> = emptyList())

@Serializable
data class FacetLink(val rel: String? = null, val value: String? = null, val properties: FacetLinkProperties? = null)

@Serializable
data class FacetLinkProperties(val numberOfItems: Int = 0)
