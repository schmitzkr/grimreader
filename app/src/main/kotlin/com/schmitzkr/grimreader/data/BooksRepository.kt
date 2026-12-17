package com.schmitzkr.grimreader.data

import com.schmitzkr.grimreader.core.api.GrimmoryClient
import com.schmitzkr.grimreader.core.api.audiobookProgressBody
import com.schmitzkr.grimreader.core.api.epubProgressBody
import com.schmitzkr.grimreader.core.api.highlightBody
import com.schmitzkr.grimreader.core.api.highlightNoteBody
import com.schmitzkr.grimreader.core.api.parseEpubProgress
import com.schmitzkr.grimreader.core.model.EpubProgress
import com.schmitzkr.grimreader.core.api.bookmarkBody
import com.schmitzkr.grimreader.core.api.inProgressOrder
import com.schmitzkr.grimreader.core.api.pageProgressBody
import com.schmitzkr.grimreader.core.api.parseAudiobookProgress
import com.schmitzkr.grimreader.core.api.parsePageProgress
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.PageProgress
import java.io.File
import com.schmitzkr.grimreader.core.api.StatusRequest
import com.schmitzkr.grimreader.core.api.RatingRequest
import com.schmitzkr.grimreader.core.model.AudiobookInfo
import com.schmitzkr.grimreader.core.model.AudiobookProgress
import com.schmitzkr.grimreader.core.model.Author
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.Bookmark
import com.schmitzkr.grimreader.core.model.Highlight
import com.schmitzkr.grimreader.core.model.ComicPageSize
import com.schmitzkr.grimreader.core.model.DashboardConfig
import com.schmitzkr.grimreader.core.model.FilterOptions
import com.schmitzkr.grimreader.core.model.Library
import com.schmitzkr.grimreader.core.model.MagicShelf
import com.schmitzkr.grimreader.core.model.Series
import com.schmitzkr.grimreader.core.model.Shelf
import com.schmitzkr.grimreader.core.api.ServerProgress
import com.schmitzkr.grimreader.core.api.resolveProgress
import com.schmitzkr.grimreader.core.api.serverProgress
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.io.IOException
import kotlinx.serialization.json.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

/** The file types this app can read on-screen, for the Continue Reading row. */
val READABLE_FILE_TYPES = listOf("EPUB", "PDF", "CBX", "FB2", "MOBI", "AZW3")

@Singleton
class BooksRepository @Inject constructor(
    private val clients: ClientHolder,
    private val progressStore: ProgressStore,
    private val network: NetworkMonitor,
) {
    private fun client(): GrimmoryClient = clients.current()
    private val api get() = client().api

    fun resetBackoff() {
        clients.client.value?.resetBackoff()
    }

    suspend fun localProgressPercentage(bookId: Long): Double? = progressStore.percentageFor(bookId)

    /**
     * Emits a book id whenever its progress changed, so every screen showing
     * it can refetch. The audio service and the readers post here.
     */
    private val _progressChanged = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    val progressChanged: SharedFlow<Long> = _progressChanged.asSharedFlow()

    fun notifyProgressChanged(bookId: Long) {
        _progressChanged.tryEmit(bookId)
    }

    suspend fun libraries(): List<Library> = api.libraries()

    /**
     * Libraries with a real book count. The server's list endpoint leaves
     * `bookCount` at zero, so each library missing one is counted through
     * the paged books endpoint (one page of one, only the total is read),
     * all in parallel. A count that fails stays at zero rather than
     * failing the list.
     */
    suspend fun librariesWithCounts(): List<Library> = coroutineScope {
        libraries().map { library ->
            if (library.bookCount > 0) CompletableDeferred(library)
            else async {
                val total = runCatching { api.books(libraryId = library.id, page = 0, size = 1).totalElements }.getOrDefault(0L)
                library.copy(bookCount = total.toInt())
            }
        }.awaitAll()
    }

    suspend fun libraryBooks(
        libraryId: Long,
        sort: String? = null,
        dir: String? = null,
        fileTypes: List<String>? = null,
        statuses: List<String>? = null,
        author: String? = null,
    ): List<Book> = api.books(
        libraryId = libraryId,
        sort = sort,
        dir = dir,
        authors = author?.let { listOf(it) },
        fileType = fileTypes?.joinToString(","),
        status = statuses?.joinToString(","),
    ).content

    suspend fun filterOptions(libraryId: Long): FilterOptions = api.filterOptions(libraryId)

    suspend fun book(id: Long): Book = api.book(id)

    suspend fun search(query: String): List<Book> = api.search(query).content

    /**
     * The `continue-*` endpoints return nothing for admin accounts (their
     * null "all libraries" set goes straight into a JPQL IN clause), so the
     * rows are built from the filtered list, the way the web dashboard
     * builds its own.
     */
    suspend fun continueListening(limit: Int = 20): List<Book> =
        inProgressOrder(inProgress(listOf("AUDIOBOOK")), limit)

    suspend fun continueReading(limit: Int = 20): List<Book> =
        inProgressOrder(inProgress(READABLE_FILE_TYPES), limit)

    private suspend fun inProgress(fileTypes: List<String>): List<Book> = api.books(
        status = "READING,RE_READING",
        fileType = fileTypes.joinToString(","),
        page = 0,
        size = 50,
    ).content

    suspend fun recentlyAdded(limit: Int = 20): List<Book> = api.recentlyAdded(limit)

    /** Books marked read; the order is applied client-side from lastReadTime. */
    suspend fun finishedBooks(size: Int = 100): List<Book> = api.books(status = "READ", page = 0, size = size).content

    suspend fun randomBooks(size: Int = 20, libraryId: Long? = null): List<Book> = api.randomBooks(size, libraryId)

    suspend fun dashboardConfig(): DashboardConfig? = try {
        api.currentUser().userSettings?.dashboardConfig
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        // Propagate transport failures so Home fails fast instead of firing every scroller against a dead server.
        throw e
    } catch (_: Exception) {
        null
    }

    // ── Browse ────────────────────────────────────────────────────────────

    suspend fun series(): List<Series> = api.series().content
    suspend fun seriesBooks(name: String): List<Book> = api.seriesBooks(name).content

    /** Every book of a series, through as many pages as it takes: a long manga or webtoon runs past one. */
    suspend fun allSeriesBooks(name: String): List<Book> {
        val all = mutableListOf<Book>()
        for (page in 0 until SERIES_MAX_PAGES) {
            val r = api.seriesBooks(name, page = page, size = SERIES_PAGE)
            all += r.content
            if (r.content.size < SERIES_PAGE || (r.totalElements > 0 && all.size >= r.totalElements)) break
        }
        return all
    }
    suspend fun authors(): List<Author> = api.authors().content
    suspend fun author(id: Long): Author = api.author(id)
    suspend fun booksByAuthor(name: String): List<Book> = api.books(authors = listOf(name), sort = "title", dir = "asc").content
    suspend fun shelves(): List<Shelf> = api.shelves()
    suspend fun shelfBooks(shelfId: Long): List<Book> = api.books(shelfId = shelfId, sort = "title", dir = "asc").content
    suspend fun magicShelves(): List<MagicShelf> = api.magicShelves()
    suspend fun magicShelfBooks(id: Long, size: Int = 100): List<Book> = api.magicShelfBooks(id, size = size).content

    fun authorPhotoUrl(authorId: Long): String = client().authorPhotoUrl(authorId)

    // ── Bookmarks ─────────────────────────────────────────────────────────

    suspend fun bookmarks(bookId: Long): List<Bookmark> = api.bookmarks(bookId)

    suspend fun addBookmark(bookId: Long, title: String?, positionMs: Long, trackIndex: Int?): Bookmark =
        api.createBookmark(bookmarkBody(bookId, title, positionMs = positionMs, trackIndex = trackIndex))

    suspend fun renameBookmark(bookmark: Bookmark, title: String) {
        api.updateBookmark(bookmark.id, buildJsonObject {
            put("title", title)
            bookmark.cfi?.let { put("cfi", it) }
        })
    }

    suspend fun deleteBookmark(id: Long) {
        api.deleteBookmark(id)
    }

    // ── Highlights ────────────────────────────────────────────────────────

    suspend fun highlights(bookId: Long): List<Highlight> = api.highlights(bookId)

    suspend fun addHighlight(bookId: Long, cfi: String, text: String, chapter: String?, note: String? = null): Highlight =
        api.createHighlight(highlightBody(bookId, cfi, text, chapter, note))

    suspend fun updateHighlightNote(id: Long, note: String): Highlight = api.updateHighlight(id, highlightNoteBody(note))

    suspend fun deleteHighlight(id: Long) {
        val response = api.deleteHighlight(id)
        if (!response.isSuccessful) throw HttpException(response)
    }

    suspend fun updateReadStatus(bookId: Long, status: String) {
        api.updateReadStatus(bookId, StatusRequest(status))
        notifyProgressChanged(bookId)
    }

    /** Mails the book's primary file to the user's default recipient; see [GrimmoryApi.sendBookToDefaultRecipient]. */
    suspend fun sendToEreader(bookId: Long) {
        val response = api.sendBookToDefaultRecipient(bookId)
        if (!response.isSuccessful) throw HttpException(response)
    }

    suspend fun updatePersonalRating(bookId: Long, rating: Int) {
        api.updatePersonalRating(bookId, RatingRequest(rating))
    }

    // ── Audiobooks ────────────────────────────────────────────────────────

    suspend fun audiobookInfo(bookId: Long): AudiobookInfo = api.audiobookInfo(bookId)

    // ── EPUB ──────────────────────────────────────────────────────────────

    suspend fun loadEpubProgress(
        bookId: Long,
        preferLocal: Boolean = false,
        remoteScope: CoroutineScope? = null,
    ): ProgressLoad<EpubProgress> =
        loadProgressWithRemote(KIND_EPUB, bookId, preferLocal, remoteScope) { parseEpubProgress(it, client().json) }

    suspend fun epubProgress(bookId: Long, preferLocal: Boolean = false): EpubProgress? =
        loadEpubProgress(bookId, preferLocal).initial

    suspend fun saveEpubProgress(bookId: Long, progress: EpubProgress, bookFileId: Long?) {
        progressStore.save(KIND_EPUB, bookId, epubProgressBody(progress, bookFileId, client().json))
    }

    suspend fun addEpubBookmark(bookId: Long, title: String?, cfi: String): Bookmark =
        api.createBookmark(bookmarkBody(bookId, title, cfi = cfi))

    // ── Page readers (comics and PDFs) ────────────────────────────────────

    suspend fun loadPageProgress(
        bookId: Long,
        format: PageFormat,
        preferLocal: Boolean = false,
        remoteScope: CoroutineScope? = null,
    ): ProgressLoad<PageProgress> =
        loadProgressWithRemote(format.name.lowercase(), bookId, preferLocal, remoteScope) { parsePageProgress(it, format, client().json) }

    suspend fun pageProgress(bookId: Long, format: PageFormat, preferLocal: Boolean = false): PageProgress? =
        loadPageProgress(bookId, format, preferLocal).initial

    /** Lands locally first; a server failure leaves it pending for retry rather than failing the caller. */
    suspend fun savePageProgress(bookId: Long, progress: PageProgress, format: PageFormat, bookFileId: Long?) {
        progressStore.save(format.name.lowercase(), bookId, pageProgressBody(progress, format, bookFileId, client().json))
    }

    /**
     * The position to open at, per [resolveProgress]: a pending local save
     * first, else what the server says (a body, or nothing on its own 404, both
     * remembered for next time), else the remembered copy when offline.
     *
     * When [preferLocal] is true and [remoteScope] is given, the remote check
     * runs on [remoteScope] and is awaited for at most [LOCAL_PROGRESS_TIMEOUT_MS];
     * if it is still running after that, the book opens at its local copy while
     * [ProgressLoad.pendingRemote] lets the caller hold saves and jump once the
     * server answers.
     */
    private suspend fun <T> loadProgressWithRemote(
        kind: String,
        bookId: Long,
        preferLocal: Boolean,
        remoteScope: CoroutineScope?,
        parse: (JsonObject) -> T?,
    ): ProgressLoad<T> {
        val local = progressStore.get(kind, bookId)
        if (network.isOnline.value) progressStore.retryPendingLater()
        if (local?.pending == true) return ProgressLoad(local.body.let(parse))
        if (!network.isOnline.value) return ProgressLoad(local?.body?.let(parse))

        if (!preferLocal || remoteScope == null) {
            val server = fetchServerProgress(kind, bookId, throwIfNoLocal = local == null && !preferLocal)
            return ProgressLoad(resolveProgress(local, server)?.let(parse))
        }

        val remoteDeferred: Deferred<RemoteProgress<T>> = remoteScope.async {
            when (val server = fetchServerProgress(kind, bookId, throwIfNoLocal = false)) {
                is ServerProgress.Found -> parse(server.body)?.let { RemoteProgress.Found(it) } ?: RemoteProgress.None
                ServerProgress.None -> RemoteProgress.None
                ServerProgress.Unreachable -> RemoteProgress.Unreachable
            }
        }
        val settled = withTimeoutOrNull(LOCAL_PROGRESS_TIMEOUT_MS) { remoteDeferred.await() }
        if (settled != null) {
            val resolved = when (settled) {
                is RemoteProgress.Found -> settled.value
                RemoteProgress.None -> null
                RemoteProgress.Unreachable -> local?.body?.let(parse)
            }
            return ProgressLoad(resolved)
        }
        return ProgressLoad(initial = local?.body?.let(parse), pendingRemote = remoteDeferred)
    }

    private suspend fun fetchServerProgress(kind: String, bookId: Long, throwIfNoLocal: Boolean): ServerProgress = try {
        val response = api.progress(bookId)
        val answer = serverProgress(response)
        if (answer == ServerProgress.Unreachable) throw HttpException(response)
        progressStore.remember(kind, bookId, (answer as? ServerProgress.Found)?.body)
        answer
    } catch (e: HttpException) {
        if (throwIfNoLocal) throw e else ServerProgress.Unreachable
    } catch (e: IOException) {
        if (throwIfNoLocal) throw e else ServerProgress.Unreachable
    }

    /** The page numbers the server can render for a comic, in reading order. */
    suspend fun comicPages(bookId: Long): List<Int> = api.comicPages(bookId)

    /**
     * Every page's size. Asked twice if the connection gives up: the server
     * finishes measuring a long comic anyway and then answers from its cache.
     */
    suspend fun comicPageSizes(bookId: Long): List<ComicPageSize> = try {
        api.comicPageSizes(bookId)
    } catch (e: IOException) {
        api.comicPageSizes(bookId)
    }

    fun comicPageUrl(bookId: Long, page: Int): String = client().comicPageUrl(bookId, page)

    fun downloadUrl(book: Book, fileId: Long?): String = client().downloadUrl(book.id, book.downloadFileId(fileId))

    /**
     * Streams a book file to [target] (through a temp file, so a half
     * download never looks complete). [fileId] null means the primary file.
     * Cancelling the caller stops the transfer at once; a reader's cache
     * file has no other writer, so its temp file is dropped here too.
     */
    suspend fun downloadToFile(book: Book, fileId: Long?, target: File) {
        try {
            client().downloadToFile(downloadUrl(book, fileId), target)
        } catch (e: CancellationException) {
            GrimmoryClient.partFile(target).delete()
            throw e
        }
    }

    suspend fun loadAudiobookProgress(
        bookId: Long,
        preferLocal: Boolean = false,
        remoteScope: CoroutineScope? = null,
    ): ProgressLoad<AudiobookProgress> =
        loadProgressWithRemote(KIND_AUDIOBOOK, bookId, preferLocal, remoteScope) { parseAudiobookProgress(it, client().json) }

    suspend fun audiobookProgress(bookId: Long, preferLocal: Boolean = false): AudiobookProgress? =
        loadAudiobookProgress(bookId, preferLocal).initial

    /** Lands locally first; a server failure leaves it pending for retry rather than failing the caller. */
    suspend fun saveAudiobookProgress(bookId: Long, progress: AudiobookProgress, bookFileId: Long?) {
        progressStore.save(KIND_AUDIOBOOK, bookId, audiobookProgressBody(progress, bookFileId, client().json))
    }

    fun coverUrl(book: Book): String = client().coverUrl(book.id, book.isAudiobook, book.coverVersion)
    fun coverUrl(bookId: Long, audiobook: Boolean): String = client().coverUrl(bookId, audiobook, null)
    fun fallbackCoverUrl(book: Book): String = client().fallbackCoverUrl(book.id, book.coverVersion)

    /**
     * The art to show while listening to [book]: its audiobook art when the
     * server has some, else the book cover. A book whose primary file is an
     * ebook would otherwise play under its portrait ebook cover even when
     * its audio carries square art of its own. Unreachable: [coverUrl].
     */
    suspend fun listeningCoverUrl(book: Book): String {
        if (!network.isOnline.value) return coverUrl(book)
        val c = client()
        val audio = c.coverUrl(book.id, audiobook = true, book.coverVersion)
        val found = try {
            withTimeoutOrNull(LOCAL_PROGRESS_TIMEOUT_MS) { c.exists(audio) } ?: return coverUrl(book)
        } catch (e: IOException) {
            return coverUrl(book)
        }
        return if (found) audio else c.fallbackCoverUrl(book.id, book.coverVersion)
    }
    fun streamUrl(bookId: Long): String = client().streamUrl(bookId)
    fun trackStreamUrl(bookId: Long, index: Int): String = client().trackStreamUrl(bookId, index)

    companion object {
        const val KIND_AUDIOBOOK = "audiobook"
        const val KIND_EPUB = "epub"
        private const val LOCAL_PROGRESS_TIMEOUT_MS = 1_500L
    }
}

private const val SERIES_PAGE = 100
/** Bounds a series fetch at 5000 books, should the server never report its total. */
private const val SERIES_MAX_PAGES = 50
