package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.model.Author
import com.schmitzkr.grimreader.core.model.AuthTokens
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.CountedOption
import com.schmitzkr.grimreader.core.model.FilterOptions
import com.schmitzkr.grimreader.core.model.MagicShelf
import com.schmitzkr.grimreader.core.model.PageResponse
import com.schmitzkr.grimreader.core.model.Series
import com.schmitzkr.grimreader.core.model.SeriesCoverBook
import com.schmitzkr.grimreader.core.model.ServerBook
import com.schmitzkr.grimreader.core.model.Shelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import okhttp3.Route
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** What a session looks like at rest: the two tokens and when the access one dies. */
data class Session(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Instant?,
) {
    /** True inside the last minute of the access token's life. */
    fun expiresSoon(now: Instant = Instant.now()): Boolean =
        expiresAt != null && expiresAt.minusSeconds(60).isBefore(now)
}

/**
 * Where the session lives while the app runs. The app persists it; the
 * client only reads and replaces it. Kept synchronous because OkHttp's
 * interceptors and authenticator run on its own threads.
 */
interface SessionStore {
    fun current(): Session?
    fun replace(session: Session?)
}

/**
 * Whether the server has rejected the session for good. State rather than
 * a one-shot event, so a collector that subscribes after the rejection
 * still sees it: the app's own launch-time user fetch can be the request
 * that triggers one, before anything is listening. Set only by a refresh
 * the server rejects while a session was present; a 401 to a request that
 * went out with no session (after a sign-out, say) is not an expiry.
 * Cleared by the next stored session and by a deliberate sign-out.
 */
class SessionEvents {
    private val _expired = MutableStateFlow(false)
    val expired: StateFlow<Boolean> = _expired.asStateFlow()
    internal fun signalExpired() {
        _expired.value = true
    }
    internal fun reset() {
        _expired.value = false
    }
}

/**
 * Builds the OkHttp client and Retrofit API for one server. Auth behaves as
 * follows, chosen after a refresh storm showed what not to do:
 *
 * - every request outside the auth endpoints and `public-settings` gets the bearer;
 * - a token inside a minute of expiry is refreshed before the request;
 * - a 401 refreshes once (single-flight) and retries;
 * - a refresh the server rejects (401/403) clears the session locally and
 *   signals [SessionEvents.expired]. A rate limit, 5xx, dead network or a
 *   gateway answering in the server's place (see [isServerRefusal]) does
 *   not: the old token is kept and the next request tries again;
 * - a request redirected to another site fails as a network error, since
 *   the server never answered it.
 *
 * [AccessTokenDto.expires] is the token's *lifetime in seconds* (7200),
 * not a timestamp.
 */
class GrimmoryClient(
    serverUrl: String,
    private val store: SessionStore,
    val events: SessionEvents = SessionEvents(),
    userAgent: String = "GrimReader",
    private val clockNanos: () -> Long = System::nanoTime,
    private val refreshCooldownNanos: Long = DEFAULT_REFRESH_COOLDOWN_NANOS,
) {
    val baseUrl: String = serverUrl.trimEnd('/')
    val apiBase: String = "$baseUrl/api/v1/"
    private val apiPrefix: String = java.net.URI(apiBase).rawPath

    /** The one origin the session's tokens may be sent to. */
    private val serverUrl: HttpUrl = apiBase.toHttpUrl()

    /** Same scheme, host and port as the configured server. */
    private fun isServerOrigin(url: HttpUrl): Boolean =
        url.scheme == serverUrl.scheme && url.host == serverUrl.host && url.port == serverUrl.port

    /** A reverse proxy moving the same host from http to https. */
    private fun isHttpsUpgrade(from: HttpUrl, to: HttpUrl): Boolean =
        from.host == to.host && !from.isHttps && to.isHttps

    private fun requireServerOrigin(url: HttpUrl) {
        require(isServerOrigin(url)) { "Refusing to fetch from a host other than the configured server" }
    }

    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        explicitNulls = false
    }

    private class RefreshCooldown(val untilNanos: Long, val cause: IOException?)

    private val refreshLock = Any()
    private val refreshCooldown = AtomicReference<RefreshCooldown?>(null)

    /**
     * Talks to the refresh endpoint without interceptors, so a refresh cannot
     * recurse, and without redirects, so the refresh token stays on the server.
     */
    private val bareClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val builder = request.newBuilder().header("User-Agent", userAgent)
            // The same client backs the player, artwork loaders and Coil, whose
            // URLs can come from outside; the bearer goes to the server only.
            if (isServerOrigin(request.url) && !isAuthPath(request.url.encodedPath, apiPrefix)) {
                var session = store.current()
                if (session != null && session.expiresSoon()) {
                    when (val outcome = refreshBlocking(session)) {
                        is RefreshOutcome.Refreshed -> session = outcome.session
                        // A transport failure on refresh means the server is unreachable right now:
                        // fail fast rather than hanging for a second full connect timeout on the
                        // same host.
                        is RefreshOutcome.Unreachable -> throw outcome.cause
                        // Server answered with 5xx/429 or rejected: best effort, let the 401 path decide.
                        RefreshOutcome.Unavailable -> {}
                    }
                }
                session?.let { builder.header("Authorization", "Bearer ${it.accessToken}") }
            }
            val response = chain.proceed(builder.build())
            if (isServerOrigin(request.url) && response.isSuccessful) clearRefreshCooldown()
            response
        })
        .addInterceptor(Interceptor { chain ->
            val asked = chain.request().url
            val response = chain.proceed(chain.request())
            val answered = response.request.url
            // A VPN gateway's login page, say. Its 200 is not the server's.
            if (isServerOrigin(asked) && !isServerOrigin(answered) && !isHttpsUpgrade(asked, answered)) {
                response.close()
                throw IOException("Redirected to another site before reaching the server")
            }
            response
        })
        .authenticator(Authenticator { _: Route?, response: Response ->
            if (!isServerOrigin(response.request.url)) return@Authenticator null
            if (isAuthPath(response.request.url.encodedPath, apiPrefix)) return@Authenticator null
            // One retry per request: a second 401 with a fresh token means
            // the account really is not allowed.
            // (A redirect also sets priorResponse, so only count earlier 401s.)
            if (response.priorResponse?.code == 401) return@Authenticator null
            // No session at all: the request went out bearer-less after a
            // sign-out, or another thread's rejected refresh already cleared
            // it and signalled. Neither is a new expiry.
            val session = store.current() ?: return@Authenticator null
            val sent = response.request.header("Authorization")
            val latest = store.current()
            // Another thread already refreshed while this request was out.
            val refreshed = if (latest != null && sent != "Bearer ${latest.accessToken}") latest
            else (refreshBlocking(session, allowCooldown = false) as? RefreshOutcome.Refreshed)?.session
            refreshed?.let {
                response.request.newBuilder()
                    .header("Authorization", "Bearer ${it.accessToken}")
                    .build()
            }
        })
        .build()

    val api: GrimmoryApi = Retrofit.Builder()
        .baseUrl(apiBase)
        .client(okHttp)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(GrimmoryApi::class.java)

    // ── Which API ─────────────────────────────────────────────────────────

    /** Set by the first answer that names a version; a client belongs to one server. */
    @Volatile
    private var browseApi: Boolean? = null

    /**
     * Whether to use the supported `/books` API rather than `/app`, which
     * Grimmory 4.0 removes and servers before 3.6.0 still need. A refused
     * check means `/app` for this one call, and is asked again next time.
     * Not reaching the server at all is thrown: the caller's own request
     * would only wait out a second timeout to say the same.
     */
    internal suspend fun usesBrowseApi(): Boolean {
        browseApi?.let { return it }
        val version = try {
            api.healthcheck().data?.version
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (version.isNullOrBlank()) return false
        return hasBrowseApi(version).also { browseApi = it }
    }

    /**
     * How many books each library holds, counted in parallel by asking for
     * a page of one and reading its total. A library whose count fails is
     * left out.
     */
    suspend fun libraryBookCounts(libraryIds: Collection<Long>): Map<Long, Long> {
        if (libraryIds.isEmpty()) return emptyMap()
        val browse = try {
            usesBrowseApi()
        } catch (_: IOException) {
            return emptyMap()
        }
        return coroutineScope {
            libraryIds.map { id ->
                async {
                    try {
                        id to if (browse) api.booksPage(facet = facets("library" to id), size = 1).page.totalElements
                        else api.books(libraryId = id, page = 0, size = 1).totalElements
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }

    // ── One book ──────────────────────────────────────────────────────────

    /**
     * A book with its description and files. The percentage in it is for
     * show; where to resume comes from [GrimmoryApi.progress], because this
     * answer can leave out an audiobook's position.
     */
    suspend fun book(id: Long): Book = if (usesBrowseApi()) api.serverBook(id).toBook() else api.book(id)

    /**
     * [body], a `/progress` answer, with the chapter and percentages added
     * when the server knows the ebook's place but has no CFI for it.
     */
    suspend fun withEpubPlace(bookId: Long, body: JsonObject): JsonObject {
        if (!lacksEpubPlace(body)) return body
        val place = api.serverBookJson(bookId)["epubProgress"] as? JsonObject ?: return body
        return JsonObject(body + ("epubProgress" to place))
    }

    /**
     * Books like this one, the closest first. 3.6.0 sends them in that
     * order; before it each came unordered as `{book, similarityScore}`.
     *
     * Always asks for the server's maximum: it keeps the list it works out
     * for the first request, so a shorter one would shorten the web app's too.
     */
    suspend fun recommendedBooks(bookId: Long, count: Int): List<Book> =
        api.recommendations(bookId)
            .sortedByDescending { (it["similarityScore"] as? JsonPrimitive)?.doubleOrNull ?: 0.0 }
            .map { json.decodeFromJsonElement<ServerBook>(it["book"] as? JsonObject ?: it).toBook() }
            .distinctBy { it.id }
            .take(count)

    /** Throws [HttpException] when the server refuses. */
    suspend fun updateReadStatus(bookId: Long, status: String) {
        val response = if (usesBrowseApi()) api.updateBookStatus(BookStatusRequest(listOf(bookId), status))
        else api.updateReadStatus(bookId, StatusRequest(status))
        if (!response.isSuccessful) throw HttpException(response)
    }

    /** Throws [HttpException] when the server refuses. */
    suspend fun updatePersonalRating(bookId: Long, rating: Int) {
        val response = if (usesBrowseApi()) api.updateBookRating(BookRatingRequest(listOf(bookId), rating))
        else api.updatePersonalRating(bookId, RatingRequest(rating))
        if (!response.isSuccessful) throw HttpException(response)
    }

    // ── Book lists ────────────────────────────────────────────────────────

    /** One page of `/books/page`, in this app's terms. */
    private suspend fun browse(
        selections: List<Pair<String, Any>> = emptyList(),
        sort: String,
        query: String? = null,
        page: Int = 0,
        size: Int = BROWSE_PAGE_SIZE,
    ): PageResponse<Book> =
        api.booksPage(facets(*selections.toTypedArray()), sort, query, page, size.coerceIn(1, BROWSE_PAGE_SIZE)).toPageResponse()

    /**
     * Books being read in one of [fileTypes], the last read first. From
     * `/app` this reads every one and sorts here: its own `continue-*`
     * routes return nothing for an admin, and its order by last read is
     * not steady.
     */
    suspend fun inProgressBooks(fileTypes: List<String>, limit: Int): List<Book> {
        val statuses = listOf("READING", "RE_READING")
        val books = if (usesBrowseApi()) {
            browse(statuses.map { "read_status" to it } + fileTypes.map { "file_type" to it }, "-lastReadTime", size = limit).content
        } else {
            allBooks(status = statuses.joinToString(","), fileType = fileTypes.joinToString(","), sort = "title", dir = "asc")
        }
        return inProgressOrder(books, limit)
    }

    /** The newest books; `/app` leaves out any added more than 30 days ago. */
    suspend fun recentlyAddedBooks(limit: Int): List<Book> =
        if (usesBrowseApi()) browse(sort = "-addedOn", size = limit).content else api.recentlyAdded(limit)

    suspend fun randomBooks(size: Int): List<Book> =
        if (usesBrowseApi()) browse(sort = "random", size = size).content else api.randomBooks(size)

    /** The newest matches: up to 100, or 50 from `/app`. */
    suspend fun searchBooks(query: String): List<Book> =
        if (usesBrowseApi()) browse(sort = "-addedOn", query = query).content else api.search(query).content

    /** A few books of a magic shelf, up to 100, or 50 from `/app`: enough for a row on Home. */
    suspend fun magicShelfSample(id: Long, size: Int): List<Book> =
        if (usesBrowseApi()) browse(listOf("shelf" to "magic:$id"), "-addedOn", size = size).content
        else api.magicShelfBooks(id, size = size).content

    /**
     * Every book matching the filters, however many pages that takes; see
     * [completeList]. [onFirstPage] gets the start of a long list early.
     *
     * [fileType] and [status] are comma-separated alternatives. A [status]
     * that takes in `UNSET` is applied here, not by the server:
     * its filter leaves out a book whose status was cleared, though it sends
     * that book without a status like any other nobody opened.
     */
    suspend fun allBooks(
        libraryId: Long? = null,
        sort: String? = null,
        dir: String? = null,
        authors: List<String>? = null,
        fileType: String? = null,
        status: String? = null,
        shelfId: Long? = null,
        onFirstPage: (List<Book>) -> Unit = {},
    ): List<Book> {
        val wanted = status?.split(",")?.takeIf { UNSET_STATUS in it }
        val serverStatus = status.takeIf { wanted == null }
        fun matching(books: List<Book>) =
            if (wanted == null) books else books.filter { (it.readStatus ?: UNSET_STATUS) in wanted }
        val showStart = { first: List<Book> ->
            // With none in it, the start would read as an empty list.
            matching(first).takeIf { it.isNotEmpty() }?.let(onFirstPage) ?: Unit
        }
        if (usesBrowseApi()) {
            val selections = listOfNotNull(libraryId?.let { "library" to it }, shelfId?.let { "shelf" to it }) +
                authors.orEmpty().map { "author" to it } +
                fileType?.split(",").orEmpty().map { "file_type" to it } +
                serverStatus?.split(",").orEmpty().map { "read_status" to it }
            return matching(completeSteadyList(Book::id, { page -> browse(selections, browseSort(sort, dir), page = page) }, showStart))
        }
        // The empty name keeps the server from splitting a lone "Doe, Jane" at its comma, as in [facets].
        val names = authors?.plus("")
        fun inOrder(sort: String?, dir: String?): suspend (Int) -> PageResponse<Book> = { page ->
            api.books(libraryId, page, APP_PAGE_SIZE, sort, dir, names, fileType, serverStatus, shelfId)
        }
        val asked = inOrder(sort, dir)
        val walks = if (sort == "title") listOf(asked, inOrder("addedon", "desc")) else listOf(inOrder("title", "asc"), asked)
        return matching(completeList(Book::id, bookOrder(sort, dir), asked, walks, showStart))
    }

    suspend fun allSeriesBooks(name: String): List<Book> {
        if (usesBrowseApi()) {
            return completeSteadyList(Book::id, { page -> browse(listOf("series" to name), "seriesNumber,title", page = page) })
        }
        fun inOrder(sort: String?): suspend (Int) -> PageResponse<Book> = { page ->
            api.seriesBooks(name, page, sort = sort, dir = sort?.let { "asc" })
        }
        // By number, the server's default.
        val asked = inOrder(null)
        return completeList(Book::id, seriesBookOrder, asked, listOf(asked, inOrder("title")))
    }

    suspend fun allMagicShelfBooks(id: Long): List<Book> {
        if (usesBrowseApi()) {
            return completeSteadyList(Book::id, { page -> browse(listOf("shelf" to "magic:$id"), "-addedOn", page = page) })
        }
        val asked: suspend (Int) -> PageResponse<Book> = { page -> api.magicShelfBooks(id, page) }
        // The shelf's own route cannot be sorted.
        val byTitle: suspend (Int) -> PageResponse<Book> = { page ->
            api.books(magicShelfId = id, page = page, sort = "title", dir = "asc")
        }
        return completeList(Book::id, bookOrder(null, null), asked, listOf(byTitle, asked))
    }

    // ── Browse ────────────────────────────────────────────────────────────

    /**
     * Every series, the last read first and then the last added to. Neither
     * API can sort a whole list of series by last read, so that is done
     * here; if the reading history cannot be had, the list comes without.
     */
    suspend fun allSeries(): List<Series> = coroutineScope {
        val read = async {
            try {
                recentlyReadBooks()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        val series = if (usesBrowseApi()) browseSeries() else appSeries()
        lastReadFirst(series, read.await())
    }

    /** Books that were ever opened, the last first; from the new API, the latest [MAX_READ_PAGES] pages of them. */
    private suspend fun recentlyReadBooks(): List<Book> {
        if (!usesBrowseApi()) {
            return allBooks(status = "READING,RE_READING,PAUSED,PARTIALLY_READ,READ,ABANDONED", sort = "title", dir = "asc")
        }
        val books = mutableListOf<Book>()
        for (page in 0 until MAX_READ_PAGES) {
            val next = browse(sort = "-lastReadTime", page = page).content
            books += next.filter { it.lastReadTime != null }
            if (next.size < BROWSE_PAGE_SIZE || next.last().lastReadTime == null) break
        }
        return books
    }

    /**
     * The series list put together from the filter's names and counts and
     * the first book of each series, for its cover and author. Newest
     * first: a book's id grows with each one added.
     */
    private suspend fun browseSeries(): List<Series> = coroutineScope {
        val counted = async { seriesCounts() }
        val finished = async { seriesCounts("read_status" to "READ").associate { seriesKey(it.name) to it.count } }
        val series = counted.await().distinctBy { seriesKey(it.name) }
        val slots = Semaphore(4)
        val firstBooks = requestSizedGroups(series.map { it.name }).map { names ->
            async {
                slots.withPermit {
                    val selections = names.map { "series" to it }.toTypedArray()
                    api.booksPage(facets(*selections), sort = "seriesName", collapseSeries = true).content
                }
            }
        }.awaitAll().flatten().associateBy { seriesKey(it.metadata?.seriesName.orEmpty()) }
        val read = finished.await()
        series.sortedByDescending { firstBooks[seriesKey(it.name)]?.seriesBookIds?.maxOrNull() ?: 0L }.map {
            val first = firstBooks[seriesKey(it.name)]?.toBook()
            Series(
                seriesName = it.name,
                bookCount = it.count,
                authors = first?.authors.orEmpty(),
                booksRead = read[seriesKey(it.name)] ?: 0,
                coverBooks = listOfNotNull(
                    first?.let { b -> SeriesCoverBook(b.id, b.coverUpdatedOn, b.seriesNumber, b.primaryFileType) },
                ),
            )
        }
    }

    private suspend fun seriesCounts(vararg selections: Pair<String, Any>): List<CountedOption> {
        val values = mutableListOf<CountedOption>()
        for (page in 0 until MAX_SERIES_PAGES) {
            val answer = api.bookFacet("series", facets(*selections), page)
            values += answer.values
            if (!answer.hasNext) break
        }
        return values
    }

    private suspend fun appSeries(): List<Series> {
        val asked: suspend (Int) -> PageResponse<Series> = { page -> api.series(page) }
        val byName: suspend (Int) -> PageResponse<Series> = { page -> api.series(page, sort = "name", dir = "asc") }
        return completeList(Series::seriesName, newestSeriesFirst, asked, listOf(byName, asked))
    }

    suspend fun allAuthors(): List<Author> {
        if (usesBrowseApi()) {
            return completeSteadyList(Author::id, { page ->
                val answer = api.authorsPage("name", page)
                PageResponse(answer.content, answer.page.number, answer.page.size, answer.page.totalElements)
            })
        }
        val asked: suspend (Int) -> PageResponse<Author> = { page -> api.authors(page) }
        return completeList(Author::id, compareBy { it.name.lowercase() }, asked, listOf(asked))
    }

    /** An author's name and description; the book count is only certain in [allAuthors]. */
    suspend fun author(id: Long): Author = if (usesBrowseApi()) api.serverAuthor(id) else api.author(id)

    suspend fun shelves(): List<Shelf> = if (usesBrowseApi()) api.serverShelves() else api.shelves()

    suspend fun magicShelves(): List<MagicShelf> = if (usesBrowseApi()) api.serverMagicShelves() else api.magicShelves()

    /** How many books of a library there are of each file type and read status, the filters the app shows. */
    suspend fun filterOptions(libraryId: Long): FilterOptions {
        if (!usesBrowseApi()) return api.filterOptions(libraryId)
        return coroutineScope {
            val library = facets("library" to libraryId)
            val fileTypes = async { api.bookFacet("file_type", library).values }
            val readStatuses = async { api.bookFacet("read_status", library).values }
            FilterOptions(fileTypes = fileTypes.await(), readStatuses = readStatuses.await())
        }
    }

    /** Headers for loaders outside Retrofit (cover images, the audio player). */
    fun authHeaders(): Map<String, String> =
        store.current()?.let { mapOf("Authorization" to "Bearer ${it.accessToken}") } ?: emptyMap()

    /**
     * The body of [url] fetched through the authenticated client, for a
     * loader outside Retrofit that wants the bytes themselves (notification
     * artwork). Throws [IOException] when the server refuses or sends
     * nothing; cancelling the caller cancels the call. Throws
     * [IllegalArgumentException] for a URL outside the server's origin.
     */
    suspend fun fetchBytes(url: String): ByteArray = suspendCancellableCoroutine { cont ->
        val request = Request.Builder().url(url).build()
        requireServerOrigin(request.url)
        val call = okHttp.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("Server said ${it.code}")
                        val bytes = it.body?.bytes() ?: ByteArray(0)
                        if (bytes.isEmpty()) throw IOException("Empty response")
                        bytes
                    }
                })
            }
        })
    }

    /**
     * `BookMediaController`: an audiobook's art lives at `audiobook-cover`
     * and may not exist, in which case the book's `cover` is the fallback
     * (see [fallbackCoverUrl]). [version] busts the image cache after a
     * cover is regenerated.
     */
    fun coverUrl(bookId: Long, audiobook: Boolean, version: String?): String =
        versioned("${apiBase}media/book/$bookId/${if (audiobook) "audiobook-cover" else "cover"}", version)

    /**
     * Whether the server has something at [url], asked with a HEAD so no
     * body is fetched. Any refusal (a 404 for missing art, or a server that
     * does not answer HEAD) is false; a network failure throws [IOException].
     */
    suspend fun exists(url: String): Boolean =
        withCall(Request.Builder().url(url).head().build().also { requireServerOrigin(it.url) }) { it.isSuccessful }

    /** The plain book cover, for an audiobook whose own art request failed. */
    fun fallbackCoverUrl(bookId: Long, version: String?): String =
        versioned("${apiBase}media/book/$bookId/cover", version)

    private fun versioned(url: String, version: String?): String =
        if (version == null) url else "$url?v=${java.net.URLEncoder.encode(version, "UTF-8")}"

    fun authorPhotoUrl(authorId: Long): String = "${apiBase}media/author/$authorId/photo"

    fun streamUrl(bookId: Long): String = "${apiBase}audiobooks/$bookId/stream"

    fun trackStreamUrl(bookId: Long, trackIndex: Int): String =
        "${apiBase}audiobooks/$bookId/track/$trackIndex/stream"

    fun comicPageUrl(bookId: Long, page: Int): String =
        "${apiBase}media/book/$bookId/cbx/pages/$page"

    /** The primary file for null, else the per-file route (which refuses the primary file). */
    fun downloadUrl(bookId: Long, fileId: Long?): String =
        if (fileId == null) "${apiBase}books/$bookId/download" else "${apiBase}books/$bookId/files/$fileId/download"

    // ── File transfer ─────────────────────────────────────────────────────

    /**
     * Streams [url] into [target] by way of [partFile], which is renamed into
     * place only once every byte is there, so a half transfer never looks
     * complete. Returns the bytes written; [onProgress] gets the fraction
     * done whenever the server sent a length.
     *
     * Cancelling the calling coroutine really stops the transfer: the OkHttp
     * call is cancelled (the one thing that unblocks a socket read, which
     * never notices a thread interrupt) and the copy loop re-checks the job
     * before every buffer, so no more than one buffer is written after the
     * cancel, and the cancel surfaces as a [CancellationException] rather
     * than OkHttp's "Canceled" [IOException].
     *
     * A transfer that fails deletes its part file. A cancelled one leaves it
     * to the caller, who may have moved or recreated the parent directory in
     * the meantime (a download manager replacing a cancelled book does) --
     * deleting by path then could hit a successor's file of the same name.
     * A non-2xx answer throws [HttpException] with up to 64 KiB of the body.
     */
    suspend fun downloadToFile(url: String, target: File, onProgress: (Float) -> Unit = {}): Long =
        withCall(Request.Builder().url(url).build().also { requireServerOrigin(it.url) }) { response ->
            if (!response.isSuccessful) {
                throw HttpException(retrofit2.Response.error<Unit>(response.peekBody(ERROR_BODY_LIMIT), response))
            }
            val body = response.body ?: throw IOException("Empty response")
            val total = body.contentLength()
            val temp = partFile(target)
            var written = 0L
            try {
                body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(COPY_BUFFER)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            written += n
                            if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                if (!temp.renameTo(target)) throw IOException("Could not move the file into place")
            } catch (e: Throwable) {
                if (currentCoroutineContext().isActive) temp.delete()
                throw e
            }
            written
        }

    /**
     * Runs [block] on IO with the response to [request], tying the OkHttp
     * call's life to the calling coroutine's: a watcher cancels the call the
     * moment the job is cancelled, whether the call is still connecting or
     * mid-body. OkHttp then fails the blocked read with an IOException,
     * which is re-thrown as the cancellation it really is.
     */
    private suspend fun <T> withCall(request: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call = okHttp.newCall(request)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                // A no-op once the call has completed normally.
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use { block(it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            watcher.cancel()
        }
    }

    /** Stores a fresh login or refresh result; a new session is never an expired one. */
    fun storeTokens(tokens: AuthTokens) {
        store.replace(tokens.toSession())
        events.reset()
        clearRefreshCooldown()
    }

    /** Forgets the session on this device only. Deliberate, so not an expiry either. */
    fun clearSession() {
        store.replace(null)
        events.reset()
        clearRefreshCooldown()
    }

    /** Clears any refresh-failure cooldown so an explicit retry or restored network tries immediately. */
    fun resetBackoff() = clearRefreshCooldown()

    private fun clearRefreshCooldown() {
        refreshCooldown.set(null)
    }

    // ── Refresh ───────────────────────────────────────────────────────────

    private sealed interface RefreshOutcome {
        data class Refreshed(val session: Session) : RefreshOutcome
        data class Unreachable(val cause: IOException) : RefreshOutcome
        data object Unavailable : RefreshOutcome
    }

    /**
     * Refreshes [session] and returns the outcome. Serialised: concurrent
     * callers share one refresh and get its result. After an unreachable or
     * failed refresh, a short cooldown prevents queued concurrent requests
     * from serially re-hitting a dead server on startup.
     */
    private fun refreshBlocking(session: Session, allowCooldown: Boolean = true): RefreshOutcome = synchronized(refreshLock) {
        val latest = store.current()
        // Someone finished a refresh while we waited for the lock.
        if (latest != null && latest.accessToken != session.accessToken) return RefreshOutcome.Refreshed(latest)
        val cooldown = refreshCooldown.get()
        if (allowCooldown && cooldown != null && clockNanos() < cooldown.untilNanos) {
            return if (cooldown.cause != null) RefreshOutcome.Unreachable(IOException("Server unreachable", cooldown.cause))
            else RefreshOutcome.Unavailable
        }
        val call = RefreshCall(bareClient, apiBase, json, session.refreshToken)
        when (val result = call.execute()) {
            is RefreshResult.Success -> {
                refreshCooldown.set(null)
                RefreshOutcome.Refreshed(result.tokens.toSession().also { store.replace(it) })
            }
            RefreshResult.Rejected -> {
                refreshCooldown.set(null)
                store.replace(null)
                events.signalExpired()
                RefreshOutcome.Unavailable
            }
            is RefreshResult.Unreachable -> {
                refreshCooldown.set(RefreshCooldown(clockNanos() + refreshCooldownNanos, result.cause))
                RefreshOutcome.Unreachable(result.cause)
            }
            RefreshResult.Unavailable -> {
                refreshCooldown.set(RefreshCooldown(clockNanos() + refreshCooldownNanos, null))
                RefreshOutcome.Unavailable
            }
        }
    }

    private fun AuthTokens.toSession() = Session(
        accessToken = accessToken,
        refreshToken = refreshToken,
        expiresAt = expires?.let { Instant.now().plusSeconds(it) },
    )

    companion object {
        private const val COPY_BUFFER = 64 * 1024
        private const val ERROR_BODY_LIMIT = 64L * 1024

        /** The last 500 books read decide the order of the series list. */
        private const val MAX_READ_PAGES = 5

        /** Bounds the series list at 20,000. */
        private const val MAX_SERIES_PAGES = 200
        private val DEFAULT_REFRESH_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(10)

        /** Where [downloadToFile] writes before renaming into [target]: `<target>.part` beside it. */
        fun partFile(target: File): File = File(target.parentFile, "${target.name}.part")
    }
}

/**
 * True for the endpoints that must go out without a bearer and are never
 * retried on a 401. Anchored to the API prefix so a user-controlled path
 * segment named `auth` (a series, say) is not mistaken for one.
 */
internal fun isAuthPath(path: String, apiPrefix: String): Boolean =
    path.startsWith("${apiPrefix}auth/") || path == "${apiPrefix}public-settings"

internal sealed interface RefreshResult {
    data class Success(val tokens: AuthTokens) : RefreshResult
    /** 401/403 from the server itself: the refresh token is dead. */
    data object Rejected : RefreshResult
    /** Network/transport failure: server could not be reached. */
    data class Unreachable(val cause: IOException) : RefreshResult
    /** Server answered with 5xx/429 or an unreadable body: try again later with the old token. */
    data object Unavailable : RefreshResult
}

/** A synchronous refresh, since it runs inside OkHttp's own threads. */
internal class RefreshCall(
    private val client: OkHttpClient,
    private val apiBase: String,
    private val json: Json,
    private val refreshToken: String,
) {
    fun execute(): RefreshResult {
        val body = json.encodeToString(RefreshRequest.serializer(), RefreshRequest(refreshToken))
        val request = Request.Builder()
            .url("${apiBase}auth/refresh")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> {
                        val text = response.body?.string().orEmpty()
                        RefreshResult.Success(json.decodeFromString(AuthTokens.serializer(), text))
                    }
                    (response.code == 401 || response.code == 403) &&
                        isServerRefusal(response.code, response.body?.string()) -> RefreshResult.Rejected
                    else -> RefreshResult.Unavailable
                }
            }
        } catch (e: IOException) {
            RefreshResult.Unreachable(e)
        } catch (e: Exception) {
            RefreshResult.Unavailable
        }
    }
}
