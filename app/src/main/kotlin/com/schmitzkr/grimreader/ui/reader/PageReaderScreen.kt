package com.schmitzkr.grimreader.ui.reader

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.maxBitmapSize
import coil3.request.transformations
import coil3.size.Dimension
import coil3.size.Size as CoilSize
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.PageProgress
import com.schmitzkr.grimreader.core.model.pageRatios
import com.schmitzkr.grimreader.core.comic.Spread
import com.schmitzkr.grimreader.core.comic.indexOfPage
import com.schmitzkr.grimreader.core.comic.pairPages
import com.schmitzkr.grimreader.core.comic.singlePages
import android.net.Uri
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.ComicFit
import com.schmitzkr.grimreader.data.ComicOptionLevel
import com.schmitzkr.grimreader.data.ComicOptions
import com.schmitzkr.grimreader.data.ComicPages
import com.schmitzkr.grimreader.data.comicSeriesKey
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.ProgressLoad
import com.schmitzkr.grimreader.data.ProgressSyncGate
import com.schmitzkr.grimreader.data.RemoteProgress
import com.schmitzkr.grimreader.data.RemoteResolution
import com.schmitzkr.grimreader.data.SessionKind
import com.schmitzkr.grimreader.data.SessionRepository
import com.schmitzkr.grimreader.data.Settings
import com.schmitzkr.grimreader.ui.components.BusyIndicator
import com.schmitzkr.grimreader.ui.components.ErrorState
import com.schmitzkr.grimreader.ui.components.LoadingState
import com.schmitzkr.grimreader.ui.components.MessageSnackbar
import com.schmitzkr.grimreader.ui.components.ReaderLoadingIndicator
import com.schmitzkr.grimreader.ui.friendlyError
import dagger.hilt.android.lifecycle.HiltViewModel
import com.schmitzkr.grimreader.core.series.SeriesNeighbours
import com.schmitzkr.grimreader.core.series.canContinue
import com.schmitzkr.grimreader.core.series.seriesNeighbours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.math.roundToInt

/** What a page shows: an authenticated URL for a comic page, or a rendered PDF page. */
sealed interface PageSource {
    val count: Int
    data class Comic(val urls: List<String>) : PageSource { override val count get() = urls.size }
    data class Pdf(val pages: PdfPages) : PageSource { override val count get() = pages.pageCount }
}

data class ReaderUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    val source: PageSource? = null,
    val initialIndex: Int = 0,
    /** The page last on screen: the second of two side by side, the one saved as read up to. */
    val index: Int = 0,
    /** The first page on screen: [index] itself unless two pages show side by side. */
    val firstShown: Int = 0,
    val rtl: Boolean = false,
    /** Comics only: one continuous vertical strip instead of pages turned sideways. */
    val webtoon: Boolean = false,
    /** Webtoon only: width / height of each page by index, for those known before the page has loaded. */
    val pageRatios: Map<Int, Float> = emptyMap(),
    /** Whether [pageRatios] has come in, failed, or been waited on long enough to pair pages without it. */
    val pageRatiosSettled: Boolean = false,
    /** Comics only, paged mode: how a page is sized against the screen. */
    val fit: ComicFit = ComicFit.SCREEN,
    /** Comics only: cut each page's plain border away so the art fills more of the screen. */
    val trim: Boolean = false,
    /** Comics only, paged mode: pages a screen shows. */
    val pages: ComicPages = ComicPages.ONE,
    /** Comics only, two pages a screen: the first page shows alone. */
    val coverAlone: Boolean = true,
    /** Comics only: the book's series, when it has one, for the sheet's "Remember for" choice. */
    val seriesName: String? = null,
    /** Comics only: whether the options above are kept for the whole series rather than this book. */
    val optionsPerSeries: Boolean = false,
    /** Comics only: the comics either side of this one in its series, for the buttons on the first and last page. */
    val series: SeriesNeighbours = SeriesNeighbours(),
    /** Comics only: whether the next comic in the series has a saved place to continue from. */
    val nextHasPlace: Boolean = false,
    val night: Boolean = false,
    val exiting: Boolean = false,
    val syncError: String? = null,
)

/**
 * Comics come page by page from the server; PDFs are pulled down once and
 * rendered on the device. Both save the 1-based page with the web's
 * percentage formula through the file-level progress path, so a page
 * turned here is where the web reader opens.
 */
@HiltViewModel
class PageReaderViewModel @Inject constructor(
    private val books: BooksRepository,
    private val settings: Settings,
    val volumeKeys: VolumeKeyPager,
    private val sessions: SessionRepository,
    private val downloads: DownloadManager,
    private val context: android.content.Context,
) : ViewModel() {
    val state = MutableStateFlow(ReaderUiState())
    val keepScreenOn = settings.keepScreenOn
    private var bookId = -1L
    private lateinit var format: PageFormat
    private var bookFileId: Long? = null
    private var seriesKey: String? = null
    private var pageNumbers: List<Int> = emptyList()
    private var saver: PageProgressSaver? = null
    private var pdf: PdfPages? = null
    private var syncGate = ProgressSyncGate<Int>()
    private var remoteProgressJob: Job? = null
    private var openedIndex = 0
    private var pageRatiosJob: Job? = null

    private var fromStart = false

    /** [fromStart] opens at the first page whatever the saved place ("Start next in series"). */
    fun start(bookId: Long, format: PageFormat, fromStart: Boolean = false) {
        if (this.bookId == bookId) return
        this.bookId = bookId
        this.format = format
        this.fromStart = fromStart
        viewModelScope.launch { load() }
    }

    fun retry() {
        viewModelScope.launch { load() }
    }

    /** A slider jump: the pager follows through [jumpTo]. */
    val jumpTo = MutableStateFlow<Int?>(null)
    fun jump(index: Int) { syncGate.markUserMoved(); jumpTo.value = index }
    fun jumped() { jumpTo.value = null }

    private fun indexFor(progress: PageProgress?, pageCount: Int): Int = when (format) {
        PageFormat.CBX -> progress?.let { pageNumbers.indexOf(it.page).takeIf { i -> i >= 0 } } ?: 0
        PageFormat.PDF -> ((progress?.page ?: 1) - 1).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    }

    private suspend fun load() {
        state.update { it.copy(loading = true, error = null) }
        runCatching {
            downloads.awaitReady()
            // A downloaded copy opens straight from disk without waiting on the server.
            val local = downloads.record(bookId)?.takeIf { it.kind == format.bookType }
            val book = local?.book ?: runCatching { books.book(bookId) }.getOrElse { downloads.record(bookId)?.book ?: throw it }
            bookFileId = book.fileIdFor(format)
            seriesKey = comicSeriesKey(book.libraryId, book.seriesName)
            val options = if (format == PageFormat.CBX) settings.comicOptions(bookId, seriesKey) else null
            val rtl = options?.rtl ?: false
            val webtoon = options?.webtoon ?: false
            val fit = options?.fit ?: ComicFit.SCREEN
            val trim = options?.trim ?: false
            val pages = options?.pages ?: ComicPages.ONE
            val coverAlone = options?.coverAlone ?: true
            val seriesName = book.seriesName?.trim()?.takeIf { seriesKey != null }
            val perSeries = options?.perSeries ?: false
            val night = settings.readerNight()
            val source = when (format) {
                PageFormat.CBX -> {
                    val localPages = local?.let { downloads.localPages(bookId) }
                    if (localPages != null) {
                        pageNumbers = local.pages.takeIf { it.size == localPages.size } ?: (1..localPages.size).toList()
                        PageSource.Comic(localPages.map { Uri.fromFile(it).toString() })
                    } else {
                        PageSource.Comic(books.comicPages(bookId).also { pageNumbers = it }.map { books.comicPageUrl(bookId, it) })
                    }
                }
                PageFormat.PDF -> PageSource.Pdf(openPdf(book, local?.let { downloads.localBookFile(bookId) }))
            }
            if (format == PageFormat.PDF) pageNumbers = (1..source.count).toList()
            remoteProgressJob?.cancel()
            val progressLoad = if (fromStart) {
                ProgressLoad(null)
            } else {
                runCatching {
                    books.loadPageProgress(bookId, format, preferLocal = local != null, remoteScope = viewModelScope)
                }.getOrElse {
                    if (it is CancellationException) throw it
                    ProgressLoad(null)
                }
            }
            val progress = progressLoad.initial
            val pendingRemote = progressLoad.pendingRemote
            val initial = if (fromStart) 0 else indexFor(progress, source.count)
            openedIndex = initial
            syncGate = ProgressSyncGate(waitingForRemote = pendingRemote != null)
            saver = PageProgressSaver(
                scope = viewModelScope,
                pageCount = source.count,
                pageNumberAt = { pageNumbers[it] },
                persist = { books.savePageProgress(bookId, it, format, bookFileId) },
                onError = { e -> state.update { it.copy(syncError = friendlyError(e)) } },
            )
            state.update {
                it.copy(loading = false, title = book.title, source = source, initialIndex = initial, index = initial, firstShown = initial, rtl = rtl, webtoon = webtoon, fit = fit, trim = trim, pages = pages, coverAlone = coverAlone, pageRatiosSettled = false, seriesName = seriesName, optionsPerSeries = perSeries, night = night)
            }
            if (pendingRemote != null) {
                remoteProgressJob = viewModelScope.launch {
                    val remote = runCatching { pendingRemote.await() }.getOrElse {
                        if (it is CancellationException) throw it
                        RemoteProgress.Unreachable
                    }
                    val remoteIndex = when (remote) {
                        is RemoteProgress.Found -> RemoteProgress.Found(indexFor(remote.value, source.count))
                        RemoteProgress.None -> RemoteProgress.None
                        RemoteProgress.Unreachable -> RemoteProgress.Unreachable
                    }
                    when (val res = syncGate.onRemoteResolved(remoteIndex, initial) { a, b -> a == b }) {
                        is RemoteResolution.Jump -> {
                            openedIndex = res.target
                            state.update { it.copy(index = res.target, firstShown = res.target) }
                            jumpTo.value = res.target
                        }
                        is RemoteResolution.Flush -> saver?.pageChanged(res.value)
                        RemoteResolution.Ready -> {}
                    }
                }
            }
            foreground()
            pageRatiosJob?.cancel()
            pageRatiosJob = null
            if (format == PageFormat.CBX && (webtoon || pages != ComicPages.ONE)) loadPageRatios()
            if (format == PageFormat.CBX) findSeriesNeighbours(book)
        }.onFailure { e -> state.update { it.copy(loading = false, error = friendlyError(e)) } }
    }

    /**
     * Fetches the size of every page, in the background, for the webtoon strip
     * and for pairing pages two to a screen: the server may need a while to
     * measure a long comic. Without them (an older server, offline) the strip
     * sizes each page once it loads, and pages pair as if all were portrait.
     * Two-page screens wait for them a short while at most, see [RATIO_WAIT_MS];
     * ones that come in later still re-pair the pages.
     */
    private fun loadPageRatios() {
        if (pageRatiosJob != null) return
        val urls = (state.value.source as? PageSource.Comic)?.urls ?: return
        val numbers = pageNumbers
        pageRatiosJob = viewModelScope.launch {
            val waited = launch {
                delay(RATIO_WAIT_MS)
                state.update { it.copy(pageRatiosSettled = true) }
            }
            val ratios = runCatching {
                if (downloads.localPages(bookId)?.size == urls.size) localPageRatios(urls)
                else pageRatios(numbers, books.comicPageSizes(bookId))
            }.getOrElse {
                if (it is CancellationException) throw it
                waited.cancel()
                state.update { it.copy(pageRatiosSettled = true) }
                return@launch
            }
            waited.cancel()
            state.update { it.copy(pageRatios = ratios, pageRatiosSettled = true) }
        }
    }

    /**
     * Looks the book's series up once the book is open, so it never holds the
     * book back. Offline the series cannot be fetched, and the downloaded comics
     * of the series stand in for it: they are the ones that would open anyway.
     */
    private fun findSeriesNeighbours(book: Book) {
        val name = book.seriesName?.takeIf { it.isNotBlank() && book.seriesNumber != null } ?: return
        viewModelScope.launch {
            val inSeries = try {
                books.seriesBooks(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.IO) {
                    downloads.downloadedIds().mapNotNull { id -> downloads.record(id)?.takeIf { it.kind == PageFormat.CBX.bookType }?.book }
                }
            }
            val neighbours = seriesNeighbours(book, inSeries)
            state.update { it.copy(series = neighbours) }
            // Its saved place decides whether "Continue" stands beside "Start".
            val next = neighbours.next ?: return@launch
            val place = try {
                books.pageProgress(next.id, PageFormat.CBX)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            state.update { it.copy(nextHasPlace = canContinue(place)) }
        }
    }

    private suspend fun openPdf(book: Book, localFile: File?): PdfPages = withContext(Dispatchers.IO) {
        val file = localFile ?: run {
            val dir = File(context.cacheDir, "books").apply { mkdirs() }
            File(dir, "pdf_${book.id}.pdf").also { f ->
                if (!f.exists() || f.length() == 0L) books.downloadToFile(book, bookFileId, f)
            }
        }
        PdfPages(file).also { pdf = it }
    }

    /**
     * The page on screen is [index]; with two side by side, [first] is the one
     * before it. Opening the book is no move of the reader's, but opening on
     * the first of a pair shows the second too, which is then read up to.
     */
    fun pageChanged(index: Int, first: Int = index) {
        state.update { it.copy(index = index, firstShown = first) }
        val save = if (openedIndex in first until index) syncGate.onShownPastOpening(index)
        else syncGate.onPositionChanged(index, isUserMove = index != openedIndex)
        if (save) saver?.pageChanged(index)
    }

    // ── Reading sessions: the screen is visible, or it is not ─────────────

    /** Starts a session for the page on screen; a no-op before the book is loaded or while one runs. */
    fun foreground() {
        val s = saver ?: return
        if (sessions.current(SessionKind.READER)?.bookId == bookId) return
        val p = s.progressAt(state.value.index)
        sessions.begin(SessionKind.READER, bookId, format.bookType, p.percentage, p.page.toString())
    }

    fun background() {
        val s = saver ?: return
        if (syncGate.waitingForRemote && syncGate.userMoved) {
            remoteProgressJob?.cancel()
            val toSave = syncGate.onStopOrExit(state.value.index)
            if (toSave != null) viewModelScope.launch { s.saveNow(toSave) }
        }
        val p = s.progressAt(state.value.index)
        sessions.end(SessionKind.READER, p.percentage, p.page.toString())
    }

    fun setRtl(rtl: Boolean) = viewModelScope.launch {
        state.update { it.copy(rtl = rtl) }
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(rtl = rtl))
    }

    fun setWebtoon(webtoon: Boolean) = viewModelScope.launch {
        state.update { it.copy(webtoon = webtoon) }
        if (webtoon) loadPageRatios()
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(webtoon = webtoon))
    }

    fun setTrim(trim: Boolean) = viewModelScope.launch {
        state.update { it.copy(trim = trim) }
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(trim = trim))
    }

    fun setPages(pages: ComicPages) = viewModelScope.launch {
        state.update { it.copy(pages = pages) }
        if (pages != ComicPages.ONE) loadPageRatios()
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(pages = pages))
    }

    fun setCoverAlone(coverAlone: Boolean) = viewModelScope.launch {
        state.update { it.copy(coverAlone = coverAlone) }
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(coverAlone = coverAlone))
    }

    fun setFit(fit: ComicFit) = viewModelScope.launch {
        state.update { it.copy(fit = fit) }
        settings.setComicOptions(bookId, seriesKey, state.value.optionsPerSeries, ComicOptionLevel(fit = fit))
    }

    /** Keeps this book's options for its whole series, or for the book alone, carrying the current ones over. */
    fun setOptionsPerSeries(perSeries: Boolean) = viewModelScope.launch {
        val series = seriesKey ?: return@launch
        val s = state.value
        if (s.optionsPerSeries == perSeries) return@launch
        state.update { it.copy(optionsPerSeries = perSeries) }
        val current = ComicOptions(rtl = s.rtl, webtoon = s.webtoon, fit = s.fit, trim = s.trim, pages = s.pages, coverAlone = s.coverAlone, perSeries = perSeries)
        settings.keepComicOptions(bookId, series, perSeries, current)
    }

    fun toggleNight() = viewModelScope.launch {
        val night = !state.value.night
        state.update { it.copy(night = night) }
        settings.setReaderNight(night)
    }

    fun clearSyncError() = state.update { it.copy(syncError = null) }

    /** The one exit path: final save, tell the other screens, then leave. */
    fun exit(then: () -> Unit) {
        if (state.value.exiting) return
        state.update { it.copy(exiting = true) }
        remoteProgressJob?.cancel()
        viewModelScope.launch {
            val s = saver
            val toSave = syncGate.onStopOrExit(state.value.index)
            if (s != null && toSave != null && (state.value.source?.count ?: 0) > 0) s.saveNow(toSave)
            background()
            if (toSave != null) books.notifyProgressChanged(bookId)
            then()
        }
    }

    override fun onCleared() {
        pdf?.close()
    }

    private companion object {
        /** How long two-page screens wait for the page sizes before pairing pages without them. */
        const val RATIO_WAIT_MS = 3_000L
    }
}

@Composable
fun PageReaderScreen(
    bookId: Long,
    format: PageFormat,
    onBack: () -> Unit,
    /** Opens at the first page whatever the saved place. */
    fromStart: Boolean = false,
    /** Opens another comic in place of this one, for the series buttons; at its first page with `fromStart`. */
    onOpenComic: (id: Long, fromStart: Boolean) -> Unit = { _, _ -> },
    vm: PageReaderViewModel = hiltViewModel(key = "reader-${format.name}-$bookId"),
) {
    LaunchedEffect(bookId, format) { vm.start(bookId, format, fromStart) }
    val state by vm.state.collectAsStateWithLifecycle()
    var chrome by remember { mutableStateOf(true) }
    var options by remember { mutableStateOf(false) }
    // Zoom is owned per page, not by the screen: this is the index of the one
    // page currently zoomed in (ZoomableBox reports its own state, keyed by
    // its index below), and `zoomed` is derived from it for the *current*
    // page only. A neighbouring page composing (the pager keeps both
    // neighbours alive) reports false for itself, which can only clear its
    // own claim -- it can no longer clobber the zoomed page's.
    var zoomedPage by remember { mutableStateOf<Int?>(null) }
    // Trickplay page scrubbing: dragging the slider tracks a live target page and
    // shows a floating preview of it above the thumb, rather than jumping blind
    // until the finger lifts.
    var drag by remember { mutableStateOf<Float?>(null) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var sliderCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    val exit = { vm.exit(onBack) }
    BackHandler { exit() }
    // Reader sessions only count while the screen is in front.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.foreground() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.background() }

    // Immersive while the chrome is hidden; restored on leave.
    LaunchedEffect(chrome) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    // The status bar and gesture nav bar sit directly over the page (always
    // black for comics, night-mode-dependent for PDF), not over ReaderBar's
    // own themed pill, so their icon color needs to track the page, not the
    // app's own light/dark setting -- a light appearance (dark icons) stayed
    // on top of an always-black comic page otherwise.
    LaunchedEffect(state.night, format) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val pageIsLight = !state.night && format != PageFormat.CBX
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = pageIsLight
            isAppearanceLightNavigationBars = pageIsLight
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val claim = Any()
        systemBarsOwner.claim(claim)
        onDispose {
            // Another comic opened from the series buttons has set the bars up for itself by now.
            if (!systemBarsOwner.release(claim)) return@onDispose
            (view.context as? Activity)?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }

    KeepScreenOn(vm.keepScreenOn)
    Box(
        Modifier.fillMaxSize()
            .background(if (state.night || format == PageFormat.CBX) Color.Black else Color.White)
            .onGloballyPositioned { rootCoords = it },
    ) {
        when {
            state.loading -> LoadingState()
            state.error != null -> ErrorState(state.error!!, onRetry = vm::retry)
            state.source != null && state.webtoon && state.source is PageSource.Comic -> {
                val jump by vm.jumpTo.collectAsStateWithLifecycle()
                WebtoonStrip(
                    urls = (state.source as PageSource.Comic).urls,
                    // The page last on screen, so switching modes keeps the reader's place.
                    initialIndex = state.index,
                    jumpTo = jump,
                    onJumped = vm::jumped,
                    onPageChanged = vm::pageChanged,
                    onToggleChrome = { chrome = !chrome },
                    volumeKeys = vm.volumeKeys,
                    trim = state.trim,
                    knownRatios = state.pageRatios,
                )
            }
            state.source != null -> {
                val source = state.source!!
                // Two pages side by side: comics only, never in a strip, and with Auto only
                // while the screen is wider than it is tall (a phone turned on its side).
                val window = LocalWindowInfo.current.containerSize
                val twoPages = source is PageSource.Comic && when (state.pages) {
                    ComicPages.ONE -> false
                    ComicPages.TWO -> true
                    ComicPages.AUTO -> window.width > window.height
                }
                val spreads = remember(source.count, twoPages, state.coverAlone, state.pageRatios) {
                    if (twoPages) pairPages(source.count, state.pageRatios, state.coverAlone) else singlePages(source.count)
                }
                if (twoPages && !state.pageRatiosSettled) {
                    // Pairing needs to know which pages are wide spreads; a short wait (see the view model).
                    LoadingState()
                } else {
                    // A new pairing (mode, rotation, cover, late page sizes) starts a new pager, at the
                    // spread holding the first page that was on screen, so the reader keeps their place.
                    key(spreads) {
                        PagedPages(
                            source = source,
                            spreads = spreads,
                            state = state,
                            vm = vm,
                            zoomedPage = zoomedPage,
                            onZoomedPage = { zoomedPage = it },
                            onToggleChrome = { chrome = !chrome },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            ReaderBar(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp)) {
                IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(state.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (format == PageFormat.CBX) IconButton(onClick = { options = true }) {
                    Icon(Icons.Rounded.Tune, "Reading options")
                }
                if (format == PageFormat.PDF) IconButton(onClick = vm::toggleNight) {
                    Icon(if (state.night) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, "Night mode")
                }
            }
        }
        val source = state.source
        // On the first page the book before it in the series is offered, on the last the
        // one after; both on a single-page book. They show with the rest of the chrome.
        val previousInSeries = state.series.previous?.takeIf { source != null && state.firstShown == 0 }
        val nextInSeries = state.series.next?.takeIf { source != null && state.index == source.count - 1 }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(visible = chrome && previousInSeries != null, enter = fadeIn(), exit = fadeOut()) {
                previousInSeries?.let { b ->
                    SeriesBar(b, next = false) {
                        TextButton(onClick = { vm.exit { onOpenComic(b.id, false) } }) { Text("Open") }
                    }
                }
            }
            AnimatedVisibility(visible = chrome && nextInSeries != null, enter = fadeIn(), exit = fadeOut()) {
                nextInSeries?.let { b ->
                    SeriesBar(b, next = true) {
                        // Start always; Continue too when it has been read part of the way.
                        TextButton(onClick = { vm.exit { onOpenComic(b.id, true) } }) { Text("Start") }
                        if (state.nextHasPlace) {
                            FilledTonalButton(onClick = { vm.exit { onOpenComic(b.id, false) } }) { Text("Continue") }
                        }
                    }
                }
            }
            AnimatedVisibility(visible = chrome && source != null && source.count > 1, enter = fadeIn(), exit = fadeOut()) {
                val count = source?.count ?: 1
                val previewIndex = (drag ?: state.index.toFloat()).roundToInt().coerceIn(0, count - 1)
                // Both pages of a pair are named while they show; a drag names the one it would open.
                val shown = if (drag == null && state.firstShown < state.index) "${state.firstShown + 1}–${state.index + 1}" else "${previewIndex + 1}"
                ReaderBar(Modifier.fillMaxWidth()) {
                    Text("$shown / $count", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp))
                    Spacer(Modifier.width(12.dp))
                    Slider(
                        value = drag ?: state.index.toFloat(),
                        onValueChange = { drag = it },
                        onValueChangeFinished = { drag?.let { vm.jump(it.roundToInt()) }; drag = null },
                        valueRange = 0f..(count - 1).toFloat(),
                        modifier = Modifier.weight(1f).padding(end = 8.dp).onGloballyPositioned { sliderCoords = it }
                            .semantics {
                                contentDescription = "Page"
                                stateDescription = "Page ${previewIndex + 1} of $count"
                            },
                    )
                }
            }
        }
        // The trickplay-style preview bubble: while the slider is being dragged, a small
        // thumbnail of the page under the thumb floats above it, so the target page can be
        // seen before the finger lifts rather than only after the jump lands.
        val previewDrag = drag
        val previewRoot = rootCoords
        val previewSlider = sliderCoords
        if (previewDrag != null && source != null && source.count > 1 && previewRoot != null && previewSlider != null) {
            val count = source.count
            val previewIndex = previewDrag.roundToInt().coerceIn(0, count - 1)
            val sliderTopLeft = previewRoot.localPositionOf(previewSlider, Offset.Zero)
            val fraction = (previewDrag / (count - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            val centerX = sliderTopLeft.x + fraction * previewSlider.size.width
            val density = LocalDensity.current
            val widthPx = with(density) { PREVIEW_WIDTH.roundToPx() }
            val heightPx = with(density) { PREVIEW_HEIGHT.roundToPx() }
            val gapPx = with(density) { PREVIEW_GAP.roundToPx() }
            Surface(
                tonalElevation = 4.dp,
                shadowElevation = 8.dp,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .offset { IntOffset((centerX - widthPx / 2f).roundToInt(), (sliderTopLeft.y - heightPx - gapPx).roundToInt()) }
                    .width(PREVIEW_WIDTH)
                    .height(PREVIEW_HEIGHT),
            ) {
                PageThumbnail(source, previewIndex)
            }
        }
        if (options && format == PageFormat.CBX) {
            ComicOptionsSheet(onDismiss = { options = false }) {
                OptionChoices("Reading mode", listOf("Pages", "Webtoon"), selected = if (state.webtoon) 1 else 0) { vm.setWebtoon(it == 1) }
                // Direction means nothing to a strip read top to bottom.
                if (!state.webtoon) {
                    OptionChoices("Direction", listOf("Left to right", "Right to left"), selected = if (state.rtl) 1 else 0) { vm.setRtl(it == 1) }
                    // A strip is always as wide as the screen.
                    OptionChoices("Fit", listOf("Screen", "Width", "Height", "Original"), selected = state.fit.ordinal) {
                        vm.setFit(ComicFit.entries[it])
                    }
                    OptionChoices(
                        "Pages per screen",
                        listOf("One", "Two", "Auto"),
                        selected = state.pages.ordinal,
                        note = if (state.pages == ComicPages.AUTO) "Two while the screen is wider than it is tall." else null,
                    ) { vm.setPages(ComicPages.entries[it]) }
                    if (state.pages != ComicPages.ONE) {
                        OptionSwitch(
                            "Cover on its own",
                            checked = state.coverAlone,
                            note = "Turn off if the pages pair up one page off.",
                        ) { vm.setCoverAlone(it) }
                    }
                }
                OptionSwitch(
                    "Trim margins",
                    checked = state.trim,
                    // In a strip only the sides go: the space between strip pages is the artist's.
                    note = if (state.webtoon) "Left and right only, so the strip stays continuous." else "Cuts the plain white or black border around each page.",
                ) { vm.setTrim(it) }
                state.seriesName?.let { series ->
                    OptionChoices(
                        "Remember for",
                        listOf("This book", "Whole series"),
                        selected = if (state.optionsPerSeries) 1 else 0,
                        note = if (state.optionsPerSeries) "Every book in $series opens this way unless set on its own." else null,
                    ) { vm.setOptionsPerSeries(it == 1) }
                }
            }
        }

        if (state.exiting) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                ReaderLoadingIndicator()
            }
        }
        state.syncError?.let {
            MessageSnackbar("Could not sync reading progress: $it", onDismiss = vm::clearSyncError, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
        }
    }
}

/**
 * The paged reader: one [Spread] (a page, or two side by side) a screen,
 * turned sideways. The pager counts spreads; the view model hears pages,
 * the last one on screen as read up to.
 */
@Composable
private fun PagedPages(
    source: PageSource,
    spreads: List<Spread>,
    state: ReaderUiState,
    vm: PageReaderViewModel,
    zoomedPage: Int?,
    onZoomedPage: (Int?) -> Unit,
    onToggleChrome: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = spreads.indexOfPage(state.firstShown)) { spreads.size }
    // Each composed spread's zoom and position, so a tap or volume key can first
    // move on through a page larger than the screen before turning it.
    val pageStates = remember { HashMap<Int, PageZoomState>() }
    // The zoomed spread's index means nothing to the pager a new pairing builds.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onZoomedPage(null) } }
    fun turn(forward: Boolean) {
        scope.launch {
            if (pageStates[pager.currentPage]?.step(forward) == true) return@launch
            val target = if (forward) pager.currentPage + 1 else pager.currentPage - 1
            pager.animateScrollToPage(target.coerceIn(0, spreads.size - 1))
        }
    }
    VolumeKeyPaging(vm.volumeKeys) { forward -> turn(forward) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { i ->
            spreads.getOrNull(i)?.let { vm.pageChanged(it.last, it.first) }
        }
    }
    val jump by vm.jumpTo.collectAsStateWithLifecycle()
    LaunchedEffect(jump) {
        val target = jump ?: return@LaunchedEffect
        pager.scrollToPage(spreads.indexOfPage(target))
        // A jump within the pair on screen turns no page, so the pager reports nothing itself.
        spreads.getOrNull(pager.currentPage)?.let { vm.pageChanged(it.last, it.first) }
        vm.jumped()
    }
    // Gesture rules follow the current spread alone: the pager stops
    // swiping and edge taps stop turning pages only while *it* is zoomed.
    val zoomed = zoomedPage == pager.currentPage
    HorizontalPager(
        state = pager,
        reverseLayout = state.rtl,
        userScrollEnabled = !zoomed,
        beyondViewportPageCount = 1,
        modifier = Modifier.fillMaxSize(),
    ) { index ->
        val spread = spreads[index]
        // Fit applies to comics; a PDF page is always fitted to the screen.
        val fit = if (source is PageSource.Comic) state.fit else ComicFit.SCREEN
        val zoomState = remember(fit, state.rtl) { PageZoomState(fit, state.rtl, atEnd = index < pager.currentPage) }
        androidx.compose.runtime.DisposableEffect(zoomState, index) {
            pageStates[index] = zoomState
            onDispose { if (pageStates[index] === zoomState) pageStates.remove(index) }
        }
        ZoomableBox(
            // Edges turn the page (left back, right forward), first moving
            // on through a page larger than the screen; the middle third
            // toggles the chrome, same split the EPUB reader uses.
            // Disabled while zoomed in, same as the pager's own swipe-to-turn.
            onTap = { x ->
                when {
                    zoomed -> onToggleChrome()
                    x < 0.3f -> turn(forward = false)
                    x > 0.7f -> turn(forward = true)
                    else -> onToggleChrome()
                }
            },
            onZoomChanged = { z -> onZoomedPage(if (z) index else zoomedPage.takeIf { it != index }) },
            // A spread that stops being current is held back at 1× by the box
            // itself, so a zoomed spread jumped away from (slider) reopens at fit,
            // and waits at the side the reader will arrive from.
            current = pager.currentPage == index,
            before = index < pager.currentPage,
            state = zoomState,
        ) {
            val second = spread.second
            when {
                source is PageSource.Comic && second != null ->
                    ComicSpread(source.urls[spread.first], source.urls[second], spread.first, zoomState, state.trim, state.rtl, state.pageRatios)
                source is PageSource.Comic -> ComicPage(source.urls[spread.first], spread.first, zoomState, state.trim)
                source is PageSource.Pdf -> PdfPage(source.pages, spread.first, night = state.night)
            }
        }
    }
}

/** The comic or PDF reader the system bars are currently set up for. */
private val systemBarsOwner = LatestOwner()

private val invert = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

private val PREVIEW_WIDTH = 84.dp
private val PREVIEW_HEIGHT = 120.dp
private val PREVIEW_GAP = 12.dp

/**
 * One comic page under its [zoom]'s fit. Fitted to the screen it is drawn as
 * it always was. Otherwise it is decoded to the size the fit needs (the
 * screen's width or height, or the image's own) and laid out at that size,
 * which may be larger than the screen; the box clips and pans it.
 */
@Composable
private fun ComicPage(url: String, index: Int, zoom: PageZoomState, trim: Boolean) {
    val context = LocalPlatformContext.current
    if (zoom.fit == ComicFit.SCREEN) {
        // With trim the plain border is cut as the page decodes (see MarginTrim); the
        // trimmed page is cached under its own key, so toggling costs one pass per page.
        val screen = zoom.box
        if (trim && screen == IntSize.Zero) return
        val model: Any = remember(url, trim, screen) {
            if (!trim) url else ImageRequest.Builder(context).data(url)
                .size(CoilSize(decodeSide(screen.width, trim = true), decodeSide(screen.height, trim = true)))
                .transformations(TrimMarginsTransformation.All)
                .build()
        }
        AsyncImage(model = model, contentDescription = "Page ${index + 1}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        return
    }
    val box = zoom.box
    if (box == IntSize.Zero) return
    val request = remember(url, zoom.fit, box, trim) {
        val b = ImageRequest.Builder(context).data(url)
        if (trim) b.transformations(TrimMarginsTransformation.All)
        when (zoom.fit) {
            // The other side follows from the image; the limits keep a tall or wide
            // page sharp without letting it outgrow what a canvas will draw.
            ComicFit.WIDTH -> {
                val w = decodeSide(box.width, trim)
                b.size(CoilSize(Dimension(w), Dimension.Undefined)).maxBitmapSize(CoilSize(w, otherSideLimit(w)))
            }
            ComicFit.HEIGHT -> {
                val h = decodeSide(box.height, trim)
                b.size(CoilSize(Dimension.Undefined, Dimension(h))).maxBitmapSize(CoilSize(otherSideLimit(h, maxSide = 8192), h))
            }
            else -> b.size(CoilSize.ORIGINAL)
        }
        b.build()
    }
    val c = zoom.content
    val density = LocalDensity.current
    AsyncImage(
        model = request,
        contentDescription = "Page ${index + 1}",
        contentScale = ContentScale.Fit,
        onSuccess = { s ->
            val img = s.result.image
            if (img.width > 0 && img.height > 0) zoom.onImage(IntSize(img.width, img.height))
        },
        modifier = with(density) { Modifier.requiredSize(c.width.toDp(), c.height.toDp()) },
    )
}

/** A bar naming the previous or next comic in the series (number and title), with its [actions] at the end. */
@Composable
private fun SeriesBar(book: Book, next: Boolean, actions: @Composable RowScope.() -> Unit) {
    val number = book.seriesNumber?.let { n -> if (n % 1.0 == 0.0) n.toLong().toString() else n.toString() }
    val label = listOfNotNull(number?.let { "#$it" }, book.title.takeIf { it.isNotBlank() }).joinToString(" · ")
    ReaderBar(Modifier.fillMaxWidth()) {
        Icon(
            if (next) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious,
            contentDescription = null,
            modifier = Modifier.padding(start = 8.dp),
        )
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(if (next) "Next in series" else "Previous in series", style = MaterialTheme.typography.labelSmall)
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

/** A small, cheap render of one page for the drag-to-scrub preview bubble. */
@Composable
private fun PageThumbnail(source: PageSource, index: Int) {
    when (source) {
        is PageSource.Comic -> AsyncImage(
            model = source.urls[index],
            contentDescription = "Page ${index + 1}",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        is PageSource.Pdf -> {
            val widthPx = with(LocalDensity.current) { PREVIEW_WIDTH.roundToPx() }
            val bitmap by produceState<Bitmap?>(initialValue = null, source, index, widthPx) {
                value = runCatching { source.pages.render(index, widthPx) }.getOrNull()
            }
            val b = bitmap
            if (b != null) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = "Page ${index + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun PdfPage(pages: PdfPages, index: Int, night: Boolean) {
    val widthPx = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1)
    val bitmap by produceState<Bitmap?>(initialValue = null, pages, index, widthPx) {
        value = runCatching { pages.render(index, widthPx) }.getOrNull()
    }
    val b = bitmap
    if (b == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BusyIndicator() }
    } else {
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = "Page ${index + 1}",
            contentScale = ContentScale.Fit,
            colorFilter = if (night) invert else null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
