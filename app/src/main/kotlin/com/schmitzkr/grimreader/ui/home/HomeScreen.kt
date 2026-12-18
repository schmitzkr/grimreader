package com.schmitzkr.grimreader.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.schmitzkr.grimreader.core.dashboard.DASHBOARD_MAX_ITEMS
import com.schmitzkr.grimreader.core.dashboard.ScrollerKind
import com.schmitzkr.grimreader.core.dashboard.discoverPick
import com.schmitzkr.grimreader.core.dashboard.kind
import com.schmitzkr.grimreader.core.dashboard.nextInSeries
import com.schmitzkr.grimreader.core.dashboard.normalizeDashboard
import com.schmitzkr.grimreader.core.dashboard.recentlyFinished
import com.schmitzkr.grimreader.core.dashboard.scrollerTitle
import com.schmitzkr.grimreader.core.dashboard.seriesToContinue
import com.schmitzkr.grimreader.core.dashboard.sortBooks
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.DashboardConfig
import com.schmitzkr.grimreader.core.model.DashboardScroller
import com.schmitzkr.grimreader.core.model.ReadingTarget
import com.schmitzkr.grimreader.core.model.mayContinueReading
import com.schmitzkr.grimreader.data.AuthRepository
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.DownloadRecord
import com.schmitzkr.grimreader.data.NetworkMonitor
import com.schmitzkr.grimreader.data.Settings
import com.schmitzkr.grimreader.data.UpdateRepository
import com.schmitzkr.grimreader.data.UpdateState
import com.schmitzkr.grimreader.playback.PlayerController
import com.schmitzkr.grimreader.ui.adaptive.WindowWidth
import com.schmitzkr.grimreader.ui.adaptive.rememberWindowWidth
import com.schmitzkr.grimreader.ui.components.BookRow
import com.schmitzkr.grimreader.ui.components.BookTile
import com.schmitzkr.grimreader.ui.components.CoverAction
import com.schmitzkr.grimreader.ui.components.EmptyState
import com.schmitzkr.grimreader.ui.components.GrimCard
import com.schmitzkr.grimreader.ui.components.LoadingState
import com.schmitzkr.grimreader.ui.components.SectionLabel
import com.schmitzkr.grimreader.ui.components.UpdateBanner
import com.schmitzkr.grimreader.ui.friendlyError
import com.schmitzkr.grimreader.ui.components.screenTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalTime
import javax.inject.Inject

data class HomeRow(
    val key: String,
    val title: String,
    val kind: ScrollerKind,
    val books: List<Book>,
    val magicShelfId: Long? = null,
)

sealed interface HomeUiState {
    data object Loading : HomeUiState
    /** Server unreachable or device offline: shows downloaded books on this device with a compact banner. */
    data class Offline(
        val message: String,
        val connecting: Boolean = false,
        val refreshing: Boolean = false,
    ) : HomeUiState
    data class Ready(val rows: List<HomeRow>, val refreshing: Boolean = false) : HomeUiState
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val books: BooksRepository,
    private val settings: Settings,
    private val auth: AuthRepository,
    val updates: UpdateRepository,
    private val downloads: DownloadManager,
    private val network: NetworkMonitor,
    private val player: PlayerController,
) : ViewModel() {
    private val _state = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    val user = auth.currentUser

    private val _downloadedBooks = MutableStateFlow<List<Book>>(emptyList())
    val downloadedBooks: StateFlow<List<Book>> = _downloadedBooks.asStateFlow()

    val downloadedIds: StateFlow<Set<Long>> = downloads.state
        .map { m -> m.filterValues { it.isDone }.keys }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), downloads.downloadedIds())

    private var loadJob: Job? = null
    private var lastDashboardConfig: DashboardConfig? = null

    init {
        viewModelScope.launch {
            downloads.records.collect { records -> refreshLocalBooks(records) }
        }
        load()
        viewModelScope.launch {
            books.progressChanged.collect {
                refreshLocalBooks(downloads.records.value)
                if (_state.value is HomeUiState.Ready && network.isOnline.value) load(quiet = true)
            }
        }
        viewModelScope.launch {
            network.networkChanged.collect {
                if (_state.value is HomeUiState.Offline) load(explicitRetry = true)
            }
        }
    }

    fun coverUrl(book: Book): String =
        if (!network.isOnline.value) downloads.localCoverUri(book.id) ?: books.coverUrl(book)
        else books.coverUrl(book)

    fun fallbackCoverUrl(book: Book): String? =
        if (book.isAudiobook) books.fallbackCoverUrl(book) else null

    fun offlineCoverUrl(book: Book): String? = downloads.localCoverUri(book.id)

    fun retry() = load(explicitRetry = true)

    fun play(book: Book) = player.play(book.id)

    /** The reader for a book from a row; null when there is none, or when the book can't be loaded to find out. */
    suspend fun readingTarget(book: Book): ReadingTarget? {
        // Only the other formats depend on which files the book has.
        if (book.primaryFileType == "EPUB") return ReadingTarget.Ebook(null)
        val full = downloads.record(book.id)?.book ?: try {
            books.book(book.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return downloads.readingTarget(full)
    }

    private suspend fun refreshLocalBooks(records: Map<Long, DownloadRecord>) {
        val list = records.values
            .sortedByDescending { it.downloadedAt }
            .map { rec ->
                val pct = books.localProgressPercentage(rec.book.id)
                if (pct != null) rec.book.copy(readProgress = pct) else rec.book
            }
        _downloadedBooks.value = list
    }

    /** One row per enabled scroller in the server's layout, loaded in parallel. */
    fun load(quiet: Boolean = false, explicitRetry: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (explicitRetry) books.resetBackoff()
            downloads.awaitReady()
            refreshLocalBooks(downloads.records.value)
            val current = _state.value
            if (!network.isOnline.value) {
                if (current is HomeUiState.Ready) {
                    _state.value = current.copy(refreshing = false)
                } else {
                    _state.value = HomeUiState.Offline("No internet connection.")
                }
                return@launch
            }
            when {
                current is HomeUiState.Ready -> _state.value = current.copy(refreshing = !quiet)
                current is HomeUiState.Offline -> _state.value = current.copy(connecting = true, refreshing = !quiet)
                !quiet -> _state.value = HomeUiState.Loading
            }
            // If the server doesn't answer quickly and books are already downloaded on disk,
            // surface "On this device" right away while the connection attempt finishes.
            val fallbackTimer = if (_state.value == HomeUiState.Loading && _downloadedBooks.value.isNotEmpty()) {
                launch {
                    delay(OFFLINE_FALLBACK_DELAY_MS)
                    if (_state.value == HomeUiState.Loading) {
                        _state.value = HomeUiState.Offline("Connecting to server…", connecting = true)
                    }
                }
            } else null
            try {
                val config = if (explicitRetry) {
                    books.dashboardConfig().also { lastDashboardConfig = it }
                } else {
                    lastDashboardConfig
                        ?: auth.currentUser.value?.userSettings?.dashboardConfig
                        ?: books.dashboardConfig().also { lastDashboardConfig = it }
                }
                val scrollers = normalizeDashboard(config)
                val results = coroutineScope {
                    scrollers.map { s -> async { loadRow(s) } }.map { it.await() }
                }.filterNotNull()
                // Every server row failing means we are offline or the server is down, not
                // that the library is empty: surface the offline view instead of rows of
                // "Nothing here yet.". A previous Ready state is kept on failure.
                if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
                val serverRows = results.mapNotNull { it.getOrNull() }
                val rows = (serverRows + appRows()).filter { !(it.kind.hidesWhenEmpty && it.books.isEmpty()) }
                _state.value = HomeUiState.Ready(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current is HomeUiState.Ready) {
                    _state.update { s -> if (s is HomeUiState.Ready) s.copy(refreshing = false) else s }
                } else {
                    _state.value = HomeUiState.Offline(friendlyError(e), connecting = false, refreshing = false)
                }
            } finally {
                fallbackTimer?.cancel()
            }
        }
    }

    companion object {
        private const val OFFLINE_FALLBACK_DELAY_MS = 1_500L
    }

    /**
     * Rows the server layout has no kind for, after its own, each
     * switchable off in Settings. Both come from one fetch of the finished
     * books; Up next then reads each recently finished series once.
     */
    private suspend fun appRows(): List<HomeRow> {
        val wantUpNext = settings.homeUpNext.first()
        val wantFinished = settings.homeRecentlyFinished.first()
        if (!wantUpNext && !wantFinished) return emptyList()
        val finished = runCatching { books.finishedBooks() }.getOrDefault(emptyList())
        val rows = mutableListOf<HomeRow>()
        if (wantUpNext) {
            val next = coroutineScope {
                seriesToContinue(finished, 10).map { name ->
                    async { runCatching { nextInSeries(books.seriesBooks(name)) }.getOrNull() }
                }.awaitAll()
            }.filterNotNull()
            rows += HomeRow("app-up-next", ScrollerKind.UP_NEXT.defaultTitle, ScrollerKind.UP_NEXT, next)
        }
        if (wantFinished) {
            rows += HomeRow("app-recently-finished", ScrollerKind.RECENTLY_FINISHED.defaultTitle, ScrollerKind.RECENTLY_FINISHED, recentlyFinished(finished, DASHBOARD_MAX_ITEMS))
        }
        return rows
    }

    /** Null when the scroller has no known kind; a failed Result when its fetch threw. */
    private suspend fun loadRow(s: DashboardScroller): Result<HomeRow>? {
        val kind = s.kind ?: return null
        val max = s.maxItems?.takeIf { it > 0 } ?: DASHBOARD_MAX_ITEMS
        return runCatching {
            val list = when (kind) {
                ScrollerKind.LAST_LISTENED -> books.continueListening(max)
                ScrollerKind.LAST_READ -> books.continueReading(max)
                ScrollerKind.LATEST_ADDED -> books.recentlyAdded(max)
                ScrollerKind.RANDOM -> discoverPick(books.randomBooks(max * 2), max)
                ScrollerKind.MAGIC_SHELF -> sortBooks(
                    books.magicShelfSample(s.magicShelfId!!, size = max * 5), s.sortField, s.sortDirection,
                ).take(max)
                // Never in a server layout; built by appRows instead.
                ScrollerKind.UP_NEXT, ScrollerKind.RECENTLY_FINISHED -> emptyList()
            }
            HomeRow(
                key = s.id ?: "${s.type}-${s.order}",
                title = scrollerTitle(s),
                kind = kind,
                books = list,
                magicShelfId = s.magicShelfId,
            )
        }.onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenBook: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMagicShelf: (Long) -> Unit,
    onOpenPlayer: () -> Unit,
    onRead: (Long, ReadingTarget) -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val user by vm.user.collectAsStateWithLifecycle()
    val update by vm.updates.state.collectAsStateWithLifecycle()
    val downloadedBooks by vm.downloadedBooks.collectAsStateWithLifecycle()
    val downloadedIds by vm.downloadedIds.collectAsStateWithLifecycle()
    var laterVersion by rememberSaveable { mutableStateOf<String?>(null) }
    val wide = rememberWindowWidth() == WindowWidth.EXPANDED
    // Ends with the screen, so a slow lookup never opens a reader over wherever the user went next.
    val scope = rememberCoroutineScope()
    var continuing by remember { mutableStateOf<Job?>(null) }
    val continueAction: (ScrollerKind, Book) -> CoverAction? = { kind, book ->
        when {
            kind == ScrollerKind.LAST_LISTENED ->
                CoverAction(Icons.Rounded.PlayArrow, "Continue listening to ${book.title}") {
                    continuing?.cancel()
                    vm.play(book)
                    onOpenPlayer()
                }
            kind == ScrollerKind.LAST_READ && book.mayContinueReading ->
                CoverAction(Icons.AutoMirrored.Rounded.MenuBook, "Continue reading ${book.title}") {
                    continuing?.cancel()
                    continuing = scope.launch {
                        // Without a reader to go to, the book's page has the other ways to open it.
                        vm.readingTarget(book)?.let { onRead(book.id, it) } ?: onOpenBook(book.id)
                    }
                }
            else -> null
        }
    }

    when (val s = state) {
        HomeUiState.Loading -> LoadingState()
        is HomeUiState.Offline -> PullToRefreshBox(isRefreshing = s.refreshing, onRefresh = { vm.retry() }) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (wide) 144.dp else 120.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 160.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeHeader(displayName = user?.displayName, onOpenSearch = null, horizontalPadding = false)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OfflineBanner(
                        message = s.message,
                        connecting = s.connecting,
                        onRetry = { vm.retry() },
                    )
                }
                if (downloadedBooks.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyState(
                            "No books on this device yet. Download a book while connected to read or listen offline.",
                            icon = Icons.Outlined.CloudDownload,
                            art = true,
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                } else {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SectionLabel("On this device", Modifier.padding(0.dp))
                    }
                    items(downloadedBooks, key = { it.id }) { book ->
                        BookTile(
                            book = book,
                            coverUrl = vm.coverUrl(book),
                            onClick = { onOpenBook(book.id) },
                            fallbackUrl = vm.fallbackCoverUrl(book),
                            offlineCoverUrl = vm.offlineCoverUrl(book),
                            downloaded = true,
                        )
                    }
                }
            }
        }
        is HomeUiState.Ready -> PullToRefreshBox(isRefreshing = s.refreshing, onRefresh = { vm.retry() }) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 160.dp),
            ) {
                item {
                    HomeHeader(displayName = user?.displayName, onOpenSearch = onOpenSearch, horizontalPadding = true)
                }
                item {
                    // "Later" only hides the card until the next launch; the Settings badge stays.
                    val availableVersion = (update as? UpdateState.Available)?.release?.version
                    UpdateBanner(
                        state = if (availableVersion != null && availableVersion == laterVersion) UpdateState.Idle else update,
                        onInstall = { r -> vm.viewModelScope.launch { vm.updates.install(r) } },
                        onDismiss = { if (availableVersion != null) laterVersion = availableVersion else vm.updates.dismiss() },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (s.rows.isEmpty()) {
                    item {
                        Text(
                            "Nothing to show yet. Open a library and start something.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(s.rows, key = { it.key }) { row ->
                    SectionLabel(
                        row.title,
                        trailing = if (row.kind == ScrollerKind.MAGIC_SHELF) {
                            {
                                Icon(
                                    Icons.Rounded.AutoAwesome, null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.width(14.dp),
                                )
                            }
                        } else null,
                        modifier = if (row.magicShelfId != null) Modifier.padding(0.dp) else Modifier,
                    )
                    if (row.books.isEmpty()) {
                        Text(
                            "Nothing here yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    } else {
                        BookRow(
                            row.books,
                            coverUrl = vm::coverUrl,
                            onOpen = onOpenBook,
                            fallbackUrl = vm::fallbackCoverUrl,
                            offlineCoverUrl = vm::offlineCoverUrl,
                            downloadedIds = downloadedIds,
                            action = { continueAction(row.kind, it) },
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    displayName: String?,
    onOpenSearch: (() -> Unit)?,
    horizontalPadding: Boolean,
) {
    Row(
        Modifier
            .statusBarsPadding()
            .padding(
                start = if (horizontalPadding) 16.dp else 0.dp,
                end = if (horizontalPadding) 4.dp else 0.dp,
                top = 12.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                greeting().uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                displayName?.let { "Hello, $it" } ?: "Home",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.screenTitle(),
            )
        }
        if (onOpenSearch != null) {
            IconButton(onClick = onOpenSearch) { Icon(Icons.Rounded.Search, "Search") }
        }
    }
}

@Composable
private fun OfflineBanner(
    message: String,
    connecting: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GrimCard(modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (connecting) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (connecting) "Connecting to server…" else "Offline",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (!connecting) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!connecting) {
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}
