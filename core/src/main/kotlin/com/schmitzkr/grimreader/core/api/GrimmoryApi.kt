package com.schmitzkr.grimreader.core.api

import com.schmitzkr.grimreader.core.model.Author
import com.schmitzkr.grimreader.core.model.AudiobookInfo
import com.schmitzkr.grimreader.core.model.AuthTokens
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.Bookmark
import com.schmitzkr.grimreader.core.model.BrowsePage
import com.schmitzkr.grimreader.core.model.ComicPageSize
import com.schmitzkr.grimreader.core.model.CurrentUser
import com.schmitzkr.grimreader.core.model.FacetGroups
import com.schmitzkr.grimreader.core.model.FilterOptions
import com.schmitzkr.grimreader.core.model.HealthcheckResponse
import com.schmitzkr.grimreader.core.model.Highlight
import com.schmitzkr.grimreader.core.model.Library
import com.schmitzkr.grimreader.core.model.MagicShelf
import com.schmitzkr.grimreader.core.model.PageResponse
import com.schmitzkr.grimreader.core.model.PublicSettings
import com.schmitzkr.grimreader.core.model.Series
import com.schmitzkr.grimreader.core.model.ServerBook
import com.schmitzkr.grimreader.core.model.Shelf
import kotlinx.serialization.Serializable
import com.schmitzkr.grimreader.core.stats.ListeningCompletion
import com.schmitzkr.grimreader.core.stats.ListeningDay
import com.schmitzkr.grimreader.core.stats.ReadingStreak
import com.schmitzkr.grimreader.core.stats.StatsDays
import com.schmitzkr.grimreader.core.stats.StatsWeek
import com.schmitzkr.grimreader.core.stats.WeekTimelineEntry
import kotlinx.serialization.json.JsonObject
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/**
 * Grimmory's `/api/v1` surface, as this app uses it. Paths are relative to
 * `<server>/api/v1/`. Comma-joined list values (`status`, `fileType`) are
 * deliberate: Spring splits them itself, and the bracketed form some
 * clients send is not something the server's record binder accepts.
 */
interface GrimmoryApi {

    // ── Auth ──────────────────────────────────────────────────────────────

    @POST("auth/login")
    suspend fun login(@Body body: LoginRequest): AuthTokens

    @POST("auth/refresh")
    suspend fun refresh(@Body body: RefreshRequest): AuthTokens

    /** Revokes every token of the user, other devices included. */
    @POST("auth/logout")
    suspend fun logout(@Body body: RefreshRequest): Response<Unit>

    @GET("auth/oidc/state")
    suspend fun oidcState(): JsonObject

    @POST("auth/oidc/callback")
    suspend fun oidcCallback(@Body body: OidcCallbackRequest): AuthTokens

    @GET("public-settings")
    suspend fun publicSettings(): PublicSettings

    /** Answers signed out too, and names the server's version. */
    @GET("healthcheck")
    suspend fun healthcheck(): HealthcheckResponse

    @GET("users/me")
    suspend fun currentUser(): CurrentUser

    // ── Libraries and books ───────────────────────────────────────────────

    @GET("libraries")
    suspend fun libraries(): List<Library>

    /**
     * Books a page at a time, 100 at most, on 3.6.0 and later. [sort] is
     * comma-separated keys, `-` in front for descending. Build [facet] with
     * [facets]: values of one key are alternatives, different keys must all
     * match. [query] searches titles, subtitles, series, authors, genres,
     * tags and ISBNs.
     */
    @GET("books/page")
    suspend fun booksPage(
        @Query("facet") facet: List<String>? = null,
        @Query("sort") sort: String? = null,
        @Query("query") query: String? = null,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = BROWSE_PAGE_SIZE,
        /** One book for each series: its first, with the ids of them all. */
        @Query("collapse_series") collapseSeries: Boolean? = null,
    ): BrowsePage<ServerBook>

    /** The values of one filter among the books matching [facet]. Only the named ones, such as `series`, come in pages. */
    @GET("books/facets/{name}")
    suspend fun bookFacet(
        @Path("name") name: String,
        @Query("facet") facet: List<String>? = null,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = BROWSE_PAGE_SIZE,
    ): FacetGroups

    @GET("authors/page")
    suspend fun authorsPage(
        @Query("sort") sort: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = BROWSE_PAGE_SIZE,
    ): BrowsePage<Author>

    /** Without the book count and photo flag, which only the list has. */
    @GET("authors/{id}")
    suspend fun serverAuthor(@Path("id") id: Long): Author

    @GET("shelves")
    suspend fun serverShelves(): List<Shelf>

    /** The one route outside `/api/v1`. */
    @GET("../magic-shelves")
    suspend fun serverMagicShelves(): List<MagicShelf>

    /** One book, on 3.6.0 and later. The description is left out unless asked for. */
    @GET("books/{id}")
    suspend fun serverBook(@Path("id") id: Long, @Query("withDescription") withDescription: Boolean = true): ServerBook

    /** The same answer unparsed, for the ebook position `app/books/{id}/progress` leaves out. */
    @GET("books/{id}")
    suspend fun serverBookJson(@Path("id") id: Long): JsonObject

    /** Read through [GrimmoryClient.recommendedBooks]: the shape depends on the server's version. [limit] is 25 at most. */
    @GET("books/{id}/recommendations")
    suspend fun recommendations(@Path("id") id: Long, @Query("limit") limit: Int = 25): List<JsonObject>

    /** An unknown status is accepted and clears the book's current one, so only send names the server has. */
    @POST("books/status")
    suspend fun updateBookStatus(@Body body: BookStatusRequest): Response<Unit>

    @PUT("books/personal-rating")
    suspend fun updateBookRating(@Body body: BookRatingRequest): Response<Unit>

    @GET("app/books")
    suspend fun books(
        @Query("libraryId") libraryId: Long? = null,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = APP_PAGE_SIZE,
        @Query("sort") sort: String? = null,
        @Query("dir") dir: String? = null,
        @Query("authors") authors: List<String>? = null,
        @Query("fileType") fileType: String? = null,
        @Query("status") status: String? = null,
        @Query("shelfId") shelfId: Long? = null,
        @Query("magicShelfId") magicShelfId: Long? = null,
    ): PageResponse<Book>

    @GET("app/books/search")
    suspend fun search(
        @Query("q") query: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 50,
    ): PageResponse<Book>

    @GET("app/books/recently-added")
    suspend fun recentlyAdded(@Query("limit") limit: Int = 10): List<Book>

    @GET("app/books/random")
    suspend fun randomBooks(
        @Query("size") size: Int = 20,
        @Query("libraryId") libraryId: Long? = null,
    ): List<Book>

    @GET("app/books/{id}")
    suspend fun book(@Path("id") id: Long): Book

    @GET("app/filter-options")
    suspend fun filterOptions(@Query("libraryId") libraryId: Long? = null): FilterOptions

    @PUT("app/books/{id}/status")
    suspend fun updateReadStatus(@Path("id") id: Long, @Body body: StatusRequest): Response<Unit>

    @PUT("app/books/{id}/rating")
    suspend fun updatePersonalRating(@Path("id") id: Long, @Body body: RatingRequest): Response<Unit>

    // ── Progress ──────────────────────────────────────────────────────────

    @GET("app/books/{id}/progress")
    suspend fun progress(@Path("id") id: Long): Response<JsonObject>

    @PUT("app/books/{id}/progress")
    suspend fun updateProgress(@Path("id") id: Long, @Body body: JsonObject): Response<Unit>

    // ── Audiobooks ────────────────────────────────────────────────────────

    @GET("audiobooks/{id}/info")
    suspend fun audiobookInfo(@Path("id") id: Long): AudiobookInfo

    // ── Comics ────────────────────────────────────────────────────────────

    @GET("cbx/{id}/pages")
    suspend fun comicPages(@Path("id") id: Long): List<Int>

    /** Every page's size. The first call for a book can be slow, as the server opens each page; 3.0.0 or later. */
    @GET("cbx/{id}/page-dimensions")
    suspend fun comicPageSizes(@Path("id") id: Long): List<ComicPageSize>

    // ── Browse ────────────────────────────────────────────────────────────

    @GET("app/series")
    suspend fun series(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = APP_PAGE_SIZE,
        @Query("sort") sort: String? = null,
        @Query("dir") dir: String? = null,
    ): PageResponse<Series>

    @GET("app/series/{name}/books")
    suspend fun seriesBooks(
        @Path("name") name: String,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = APP_PAGE_SIZE,
        @Query("sort") sort: String? = null,
        @Query("dir") dir: String? = null,
    ): PageResponse<Book>

    @GET("app/authors")
    suspend fun authors(
        @Query("page") page: Int = 0,
        @Query("size") size: Int = APP_PAGE_SIZE,
    ): PageResponse<Author>

    @GET("app/authors/{id}")
    suspend fun author(@Path("id") id: Long): Author

    @GET("app/shelves")
    suspend fun shelves(): List<Shelf>

    @GET("app/shelves/magic")
    suspend fun magicShelves(): List<MagicShelf>

    @GET("app/shelves/magic/{id}/books")
    suspend fun magicShelfBooks(
        @Path("id") id: Long,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = APP_PAGE_SIZE,
    ): PageResponse<Book>

    // ── Bookmarks ─────────────────────────────────────────────────────────

    @GET("bookmarks/book/{id}")
    suspend fun bookmarks(@Path("id") bookId: Long): List<Bookmark>

    @POST("bookmarks")
    suspend fun createBookmark(@Body body: JsonObject): Bookmark

    @PUT("bookmarks/{id}")
    suspend fun updateBookmark(@Path("id") id: Long, @Body body: JsonObject): Response<Unit>

    @DELETE("bookmarks/{id}")
    suspend fun deleteBookmark(@Path("id") id: Long): Response<Unit>

    // ── Highlights ────────────────────────────────────────────────────────

    @GET("annotations/book/{id}")
    suspend fun highlights(@Path("id") bookId: Long): List<Highlight>

    @POST("annotations")
    suspend fun createHighlight(@Body body: JsonObject): Highlight

    @PUT("annotations/{id}")
    suspend fun updateHighlight(@Path("id") id: Long, @Body body: JsonObject): Highlight

    @DELETE("annotations/{id}")
    suspend fun deleteHighlight(@Path("id") id: Long): Response<Unit>

    // ── Email ─────────────────────────────────────────────────────────────

    /**
     * Quick send: the server mails the primary file to the user's default
     * recipient through the default provider. A 204 means the send was
     * queued, not delivered; a failure after that only reaches the server's
     * log. With no default recipient or provider configured it answers 404.
     * Returned as a [Response] like the other bodyless calls; the caller
     * must check [Response.isSuccessful].
     */
    @POST("email/book/{id}")
    suspend fun sendBookToDefaultRecipient(@Path("id") id: Long): Response<Unit>

    // ── Sessions and stats ────────────────────────────────────────────────

    @POST("reading-sessions")
    suspend fun createReadingSession(@Body body: JsonObject): Response<Unit>

    /** [tz] is an IANA zone, whose days and weeks are counted. */
    @GET("stats/reading/days")
    suspend fun statsDays(@Query("year") year: Int, @Query("tz") tz: String): StatsDays

    /** [week] is an ISO week, `2026-W51`. */
    @GET("stats/reading/week")
    suspend fun statsWeek(@Query("week") week: String, @Query("tz") tz: String): StatsWeek

    // The `user-stats` routes are deprecated from 3.6.0 and only for servers before it.

    @GET("user-stats/reading/streak")
    suspend fun readingStreak(): ReadingStreak

    @GET("user-stats/reading/timeline")
    suspend fun weekTimeline(@Query("year") year: Int, @Query("week") week: Int): List<WeekTimelineEntry>

    @GET("user-stats/listening/completion")
    suspend fun listeningCompletion(): ListeningCompletion

    @GET("user-stats/listening/heatmap/monthly")
    suspend fun listeningDays(@Query("year") year: Int, @Query("month") month: Int): List<ListeningDay>

    // ── Files ─────────────────────────────────────────────────────────────

    @Streaming
    @GET("books/{id}/download")
    suspend fun downloadBook(@Path("id") id: Long): Response<ResponseBody>

    @Streaming
    @GET("books/{id}/files/{fileId}/download")
    suspend fun downloadBookFile(
        @Path("id") id: Long,
        @Path("fileId") fileId: Long,
    ): Response<ResponseBody>
}

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class RefreshRequest(val refreshToken: String)

/** What `POST /auth/oidc/callback` takes; the server redeems the code itself. */
@Serializable
data class OidcCallbackRequest(
    val code: String,
    val state: String,
    val redirectUri: String,
    val codeVerifier: String,
    val nonce: String,
)

@Serializable
data class StatusRequest(val status: String)

@Serializable
data class RatingRequest(val rating: Int)

@Serializable
data class BookStatusRequest(val bookIds: List<Long>, val status: String)

@Serializable
data class BookRatingRequest(val ids: List<Long>, val rating: Int)
