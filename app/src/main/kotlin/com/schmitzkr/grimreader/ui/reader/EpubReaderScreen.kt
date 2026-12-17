package com.schmitzkr.grimreader.ui.reader

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.webkit.WebViewAssetLoader
import com.schmitzkr.grimreader.BuildConfig
import com.schmitzkr.grimreader.core.fb2.Fb2ToEpub
import com.schmitzkr.grimreader.core.model.Bookmark
import com.schmitzkr.grimreader.core.model.EpubProgress
import com.schmitzkr.grimreader.core.model.Highlight
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.NetworkMonitor
import com.schmitzkr.grimreader.data.ProgressLoad
import com.schmitzkr.grimreader.data.ProgressSyncGate
import com.schmitzkr.grimreader.data.RemoteProgress
import com.schmitzkr.grimreader.data.RemoteResolution
import com.schmitzkr.grimreader.data.SessionKind
import com.schmitzkr.grimreader.data.SessionRepository
import com.schmitzkr.grimreader.data.Settings
import com.schmitzkr.grimreader.ui.components.EmptyState
import com.schmitzkr.grimreader.ui.components.ErrorState
import com.schmitzkr.grimreader.ui.components.LoadingState
import com.schmitzkr.grimreader.ui.components.MessageSnackbar
import com.schmitzkr.grimreader.ui.friendlyError
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject

@Serializable
data class TocEntry(val label: String = "", val href: String = "", val depth: Int = 0)

/** Text selected in the page, as a CFI range. */
data class TextSelection(val cfi: String, val text: String)

private val READER_FOOTER_HEIGHT = 22.dp
private const val CHROME_AUTO_HIDE_MS = 4_000L

/** Screens narrower than this (dp) fold Highlights and Display into the top bar's menu. */
private const val COMPACT_BAR_WIDTH_DP = 400

data class EpubUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val title: String = "",
    /** The book's URL on the asset loader's origin, once downloaded. */
    val fileUrl: String? = null,
    val initialCfi: String? = null,
    val cfi: String? = null,
    val percentage: Double = 0.0,
    val chapter: String = "",
    /** e.g. "Page 12 of 340"; empty until the first relocation. */
    val pageLabel: String = "",
    /** epub.js's own ~1024-character locations, used as a page count; null until generated (a short session may never reach it). */
    val totalLocations: Int? = null,
    val toc: List<TocEntry> = emptyList(),
    val theme: String = "light",
    val fontPct: Int = 100,
    /** `book`, `serif` or `sans`. */
    val font: String = "book",
    /** Line height as a percentage of the font size; 100 is the book's own. */
    val linePct: Int = 100,
    val bookmarks: List<Bookmark> = emptyList(),
    /** Off for FB2: its positions belong to the EPUB converted here, not to the server's file. */
    val canHighlight: Boolean = false,
    val highlights: List<Highlight> = emptyList(),
    val selection: TextSelection? = null,
    /** The highlight whose dialog is open. */
    val openHighlightId: Long? = null,
    /** Selected text waiting for a note: saved as a highlight only when the note is saved. */
    val noteDraft: TextSelection? = null,
    val highlightBusy: Boolean = false,
    val highlightError: String? = null,
    val exiting: Boolean = false,
    val syncError: String? = null,
)

/**
 * The EPUB is pulled down once into the cache and rendered by epub.js in a
 * WebView; the page reports every relocation as a CFI and a percentage,
 * which are saved through the file-level progress path the web reader
 * shares, so the two open at the same place.
 */
@HiltViewModel
class EpubReaderViewModel @Inject constructor(
    private val books: BooksRepository,
    private val settings: Settings,
    val volumeKeys: VolumeKeyPager,
    private val sessions: SessionRepository,
    private val downloads: DownloadManager,
    private val network: NetworkMonitor,
    private val context: Context,
) : ViewModel() {
    val state = MutableStateFlow(EpubUiState())
    val keepScreenOn = settings.keepScreenOn

    /** JavaScript for the page, in order. */
    val commands = MutableSharedFlow<String>(extraBufferCapacity = 32)
    private var bookId = -1L
    private var bookFileId: Long? = null
    private var saver: DebouncedSaver<EpubProgress>? = null
    private var syncGate = ProgressSyncGate<EpubProgress>()
    private var remoteProgressJob: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    private var requestedFileId: Long? = null

    /** [fileId] picks one of the book's files; null means its EPUB (or first ebook file). */
    fun start(bookId: Long, fileId: Long?, defaultTheme: String) {
        if (this.bookId == bookId) return
        this.bookId = bookId
        this.requestedFileId = fileId
        viewModelScope.launch { load(defaultTheme) }
    }

    fun retry() = viewModelScope.launch { load(state.value.theme) }

    private suspend fun load(defaultTheme: String) {
        state.update { it.copy(loading = true, error = null) }
        runCatching {
            downloads.awaitReady()
            // A downloaded copy opens straight from disk without waiting on the server.
            val local = downloads.record(bookId)
                ?.takeIf { (it.kind == "EPUB" || it.kind == "FB2") && (requestedFileId == null || requestedFileId == it.fileId) }
            val book = local?.book ?: runCatching { books.book(bookId) }.getOrElse {
                downloads.record(bookId)?.book ?: throw it
            }
            val chosen = requestedFileId?.let { id -> book.files.firstOrNull { it.id == id } }
            bookFileId = chosen?.id ?: local?.fileId ?: book.ebookFileId
            val isFb2 = local?.kind == "FB2" ||
                    (local == null && (chosen?.bookType
                        ?: book.files.firstOrNull { it.id == bookFileId }?.bookType
                        ?: book.primaryFileType) == "FB2")
            val localFile = local?.let { downloads.localBookFile(bookId) }
            val fileUrl = withContext(Dispatchers.IO) {
                if (localFile != null && !isFb2) {
                    "$ORIGIN/downloads/${book.id}/${localFile.name}"
                } else {
                    val dir = File(context.cacheDir, "books").apply { mkdirs() }
                    val suffix = bookFileId?.let { "_$it" } ?: ""
                    val epub = File(dir, "epub_${book.id}$suffix.epub")
                    if (!epub.exists() || epub.length() == 0L) {
                        if (isFb2) {
                            // No server route renders FB2; convert it here into the EPUB the reader shows.
                            val fb2 =
                                localFile ?: File(dir, "fb2_${book.id}$suffix.fb2").also { f ->
                                    if (!f.exists() || f.length() == 0L) books.downloadToFile(
                                        book,
                                        bookFileId,
                                        f
                                    )
                                }
                            // Convert into a temp file and rename on success, so a failed or
                            // interrupted conversion never leaves a partial EPUB that passes
                            // the exists()/length() cache check above.
                            val part = File(dir, epub.name + ".part")
                            var converted = false
                            try {
                                Fb2ToEpub.convert(fb2, part)
                                epub.delete()
                                check(part.renameTo(epub)) { "Could not finalise converted EPUB" }
                                converted = true
                            } finally {
                                if (!converted) part.delete()
                            }
                        } else {
                            books.downloadToFile(book, bookFileId, epub)
                        }
                    }
                    "$ORIGIN/books/${epub.name}"
                }
            }
            remoteProgressJob?.cancel()
            val progressLoad = runCatching {
                books.loadEpubProgress(
                    bookId,
                    preferLocal = local != null,
                    remoteScope = viewModelScope
                )
            }.getOrElse {
                if (it is CancellationException) throw it
                ProgressLoad(null)
            }
            val progress = progressLoad.initial
            val pendingRemote = progressLoad.pendingRemote
            syncGate = ProgressSyncGate(waitingForRemote = pendingRemote != null)
            val theme = settings.epubTheme() ?: defaultTheme
            val font = settings.epubFontPct()
            val family = settings.epubFont()
            val line = settings.epubLinePct()
            saver = DebouncedSaver(
                scope = viewModelScope,
                persist = { books.saveEpubProgress(bookId, it, bookFileId) },
                onError = { e -> state.update { it.copy(syncError = friendlyError(e)) } },
            )
            state.update {
                it.copy(
                    loading = false,
                    title = book.title,
                    fileUrl = fileUrl,
                    initialCfi = progress?.cfi,
                    cfi = progress?.cfi,
                    percentage = progress?.percentage ?: 0.0,
                    theme = theme,
                    fontPct = font,
                    font = family,
                    linePct = line,
                    canHighlight = !isFb2,
                )
            }
            if (pendingRemote != null) {
                remoteProgressJob = viewModelScope.launch {
                    val remote = runCatching { pendingRemote.await() }.getOrElse {
                        if (it is CancellationException) throw it
                        RemoteProgress.Unreachable
                    }
                    when (val res =
                        syncGate.onRemoteResolved(remote, progress) { a, b -> a?.cfi == b.cfi }) {
                        is RemoteResolution.Jump -> {
                            state.update {
                                it.copy(
                                    cfi = res.target.cfi,
                                    percentage = res.target.percentage
                                )
                            }
                            js("reader.display(${JSONObject.quote(res.target.cfi)})")
                        }

                        is RemoteResolution.Flush -> saver?.changed(res.value)
                        RemoteResolution.Ready -> {}
                    }
                }
            }
            if (network.isOnline.value) {
                loadBookmarks()
                if (!isFb2) loadHighlights()
            }
        }.onFailure { e -> state.update { it.copy(loading = false, error = friendlyError(e)) } }
    }

    /**
     * From the page: a new location on screen. Ignored once [exit] has begun:
     * the exit save is the last word, and the page can still re-report its
     * location after that (onLocationsReady re-announces the current one),
     * which would otherwise queue a debounced save behind it.
     */
    fun userMoved() = syncGate.markUserMoved()

    fun relocated(cfi: String, percentage: Double, chapter: String, pageLabel: String) {
        if (state.value.exiting) return
        state.update {
            it.copy(
                cfi = cfi,
                percentage = percentage,
                chapter = chapter,
                pageLabel = pageLabel
            )
        }
        val current = EpubProgress(cfi, percentage)
        if (syncGate.onPositionChanged(current, isUserMove = false)) saver?.changed(current)
        foreground()
    }

    fun ready(tocJson: String) {
        val toc = runCatching {
            json.decodeFromString(
                ListSerializer(TocEntry.serializer()),
                tocJson
            )
        }.getOrDefault(emptyList())
        state.update { it.copy(toc = toc) }
    }

    fun locationsReady(total: Int) = state.update { it.copy(totalLocations = total) }

    fun pageError(message: String) {
        // The Snackbar this drives is easy to miss or dismiss before it's read;
        // this is the only path (unlike onConsoleMessage) that makes a page
        // error findable afterward in a logcat capture.
        Log.e("EpubReader", "page error: $message")
        state.update { it.copy(syncError = message) }
    }

    fun clearSyncError() = state.update { it.copy(syncError = null) }

    // ── Commands to the page ──────────────────────────────────────────────

    private fun js(script: String) {
        commands.tryEmit(script)
    }

    fun next() {
        syncGate.markUserMoved(); js("reader.next()")
    }

    fun prev() {
        syncGate.markUserMoved(); js("reader.prev()")
    }

    fun goTo(target: String) {
        syncGate.markUserMoved(); js("reader.display(${JSONObject.quote(target)})")
    }

    fun goToPercentage(p: Double) {
        syncGate.markUserMoved(); js("reader.goToPercentage($p)")
    }

    fun setTheme(name: String) {
        state.update { it.copy(theme = name) }
        js("reader.setTheme(${JSONObject.quote(name)})")
        viewModelScope.launch { settings.setEpubTheme(name) }
    }

    fun setFont(name: String) {
        state.update { it.copy(font = name) }
        js("reader.setFont(${JSONObject.quote(name)})")
        viewModelScope.launch { settings.setEpubFont(name) }
    }

    fun adjustLine(delta: Int) {
        val pct = (state.value.linePct + delta).coerceIn(100, 220)
        state.update { it.copy(linePct = pct) }
        js("reader.setLineHeight($pct)")
        viewModelScope.launch { settings.setEpubLinePct(pct) }
    }

    fun adjustFont(delta: Int) {
        val pct = (state.value.fontPct + delta).coerceIn(70, 200)
        state.update { it.copy(fontPct = pct) }
        js("reader.setFontSize($pct)")
        viewModelScope.launch { settings.setEpubFontPct(pct) }
    }

    // ── Bookmarks ─────────────────────────────────────────────────────────

    private fun loadBookmarks() = viewModelScope.launch {
        runCatching { books.bookmarks(bookId) }
            .onSuccess { list -> state.update { it.copy(bookmarks = list.filter { b -> b.cfi != null }) } }
    }

    fun addBookmark() = viewModelScope.launch {
        val s = state.value
        val cfi = s.cfi ?: return@launch
        val title = s.chapter.ifBlank { "${s.percentage.toInt()}%" }
        runCatching { books.addEpubBookmark(bookId, title, cfi) }
            .onSuccess { loadBookmarks() }
            .onFailure { e -> state.update { it.copy(syncError = friendlyError(e)) } }
    }

    fun deleteBookmark(bookmark: Bookmark) = viewModelScope.launch {
        runCatching { books.deleteBookmark(bookmark.id) }
            .onSuccess { loadBookmarks() }
            .onFailure { e -> state.update { it.copy(syncError = friendlyError(e)) } }
    }

    // ── Highlights ────────────────────────────────────────────────────────

    private fun loadHighlights() = viewModelScope.launch {
        try {
            val list = books.highlights(bookId).filter { it.cfi != null }
            state.update { it.copy(highlights = list) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline, say: the book still reads fine without them.
            Log.w("EpubReader", "Highlights could not be loaded", e)
        }
    }

    fun selected(cfi: String, text: String) {
        if (state.value.canHighlight) state.update { it.copy(selection = TextSelection(cfi, text)) }
    }

    fun selectionCleared() = state.update { it.copy(selection = null) }

    fun clearSelection() {
        selectionCleared()
        js("reader.clearSelection()")
    }

    /**
     * Saves the selected text as a highlight. With [withNote] nothing is saved yet: the text
     * opens as a draft, and becomes a highlight only when its note is saved, so Cancel leaves
     * no highlight behind.
     */
    fun highlightSelection(withNote: Boolean) {
        val s = state.value
        val selection = s.selection ?: return
        // The server refuses a second highlight of exactly the same text.
        s.highlights.firstOrNull { it.cfi == selection.cfi }?.let {
            clearSelection()
            openHighlight(it.id)
            return
        }
        if (withNote) {
            clearSelection()
            state.update { it.copy(noteDraft = selection, highlightError = null) }
            return
        }
        changeHighlights(onError = { message -> state.update { it.copy(syncError = message) } }) {
            val added = books.addHighlight(bookId, selection.cfi, selection.text, s.chapter)
            state.update { it.copy(highlights = listOf(added) + it.highlights) }
            if (state.value.selection == selection) clearSelection()
        }
    }

    fun discardNoteDraft() = state.update { it.copy(noteDraft = null, highlightError = null) }

    /** Saves the draft as a highlight with [note]. A failure keeps the dialog open with the text. */
    fun saveNoteDraft(note: String) {
        val draft = state.value.noteDraft ?: return
        val chapter = state.value.chapter
        changeHighlights(::showHighlightError) {
            val added = books.addHighlight(bookId, draft.cfi, draft.text, chapter, note)
            state.update { it.copy(highlights = listOf(added) + it.highlights, noteDraft = null) }
        }
    }

    fun openHighlight(id: Long?) = state.update { it.copy(openHighlightId = id, highlightError = null) }

    fun saveNote(id: Long, note: String) = changeHighlights(::showHighlightError) {
        val saved = books.updateHighlightNote(id, note)
        state.update { s -> s.copy(highlights = s.highlights.map { if (it.id == id) saved else it }, openHighlightId = null) }
    }

    fun deleteHighlight(id: Long) = changeHighlights(::showHighlightError) {
        books.deleteHighlight(id)
        state.update { s -> s.copy(highlights = s.highlights.filter { it.id != id }, openHighlightId = null) }
    }

    private fun showHighlightError(message: String) = state.update { it.copy(highlightError = message) }

    /** Runs one change at a time, so a double tap cannot save twice. */
    private fun changeHighlights(onError: (String) -> Unit, change: suspend () -> Unit) {
        if (state.value.highlightBusy) return
        state.update { it.copy(highlightBusy = true, highlightError = null) }
        viewModelScope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(friendlyError(e))
            } finally {
                state.update { it.copy(highlightBusy = false) }
            }
        }
    }

    // ── Sessions ──────────────────────────────────────────────────────────

    fun foreground() {
        val s = state.value
        if (s.cfi == null || s.loading) return
        if (sessions.current(SessionKind.READER)?.bookId == bookId) return
        sessions.begin(SessionKind.READER, bookId, "EPUB", s.percentage, s.cfi)
    }

    fun background() {
        val s = state.value
        if (syncGate.waitingForRemote && syncGate.userMoved) {
            remoteProgressJob?.cancel()
            val toSave = syncGate.onStopOrExit(s.cfi?.let { EpubProgress(it, s.percentage) })
            if (toSave != null) viewModelScope.launch { saver?.saveNow(toSave) }
        }
        sessions.end(SessionKind.READER, s.percentage, s.cfi)
    }

    /** Final save, close the session, tell the other screens, then leave. */
    fun exit(then: () -> Unit) {
        if (state.value.exiting) return
        state.update { it.copy(exiting = true) }
        remoteProgressJob?.cancel()
        viewModelScope.launch {
            val s = state.value
            val current = s.cfi?.let { EpubProgress(it, s.percentage) }
            val toSave = syncGate.onStopOrExit(current)
            if (toSave != null) saver?.saveNow(toSave)
            background()
            if (toSave != null) books.notifyProgressChanged(bookId)
            then()
        }
    }

    companion object {
        const val ASSET_HOST = "appassets.androidplatform.net"
        const val ORIGIN = "https://$ASSET_HOST"
        const val PAGE = "$ORIGIN/assets/reader/index.html"
    }
}

/**
 * Wraps a JS statement injected via `evaluateJavascript` so a call-site
 * error (e.g. `reader` not being defined yet, if a reader asset failed to
 * load) reports through the same `Android.onError` channel a failure
 * inside a `reader.*` function body uses -- otherwise it just vanishes
 * into the discarded result callback, since `evaluateJavascript` doesn't
 * surface exceptions any other way.
 */
private fun guardedEval(js: String): String =
    "try { $js } catch (e) { window.Android && window.Android.onError('eval: ' + ((e && e.message) || e)); }"

/**
 * The page's window.Android. Calls arrive on the WebView's JS thread, so
 * every one of them hops to the main thread through [onMain] before it
 * touches anything: the ViewModel, its [DebouncedSaver] and the Compose
 * state the tap toggles are all main-thread-only (see [DebouncedSaver]),
 * and a relocation that ran straight on the JS thread used to race the
 * exit save on Main. A main-looper Handler (not `View.post`) is used so
 * the hop is unaffected by the WebView's attach state; the queue is FIFO,
 * so relocations still land in the order the page reported them.
 */
private class ReaderBridge(private val vm: EpubReaderViewModel, private val tapped: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private fun onMain(block: () -> Unit) {
        main.post(block)
    }

    @JavascriptInterface
    fun onUserMoved() = onMain { vm.userMoved() }

    @JavascriptInterface
    fun onRelocated(
        cfi: String,
        percentage: Double,
        chapter: String,
        atEnd: Boolean,
        pageLabel: String
    ) = onMain { vm.relocated(cfi, percentage, chapter, pageLabel) }

    @JavascriptInterface
    fun onReady(tocJson: String) = onMain { vm.ready(tocJson) }

    @JavascriptInterface
    fun onLocationsReady(total: Int) = onMain { vm.locationsReady(total) }

    @JavascriptInterface
    fun onError(message: String) = onMain { vm.pageError(message) }

    @JavascriptInterface
    fun onTap() = onMain(tapped)

    @JavascriptInterface
    fun onSelected(cfi: String, text: String) = onMain { vm.selected(cfi, text) }

    @JavascriptInterface
    fun onSelectionCleared() = onMain { vm.selectionCleared() }

    @JavascriptInterface
    fun onHighlightTap(id: String) = onMain { vm.openHighlight(id.toLongOrNull()) }
}

/**
 * [WebViewAssetLoader.InternalStoragePathHandler] resolves content type via
 * [android.webkit.MimeTypeMap], which has no built-in mapping for `epub`/
 * `fb2`; this wraps it to fix those up while keeping its (already
 * path-traversal-safe) file resolution.
 */
private class MimeCorrectingPathHandler(
    private val delegate: WebViewAssetLoader.PathHandler,
    private val overrides: Map<String, String>,
) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val response = delegate.handle(path) ?: return null
        overrides[path.substringAfterLast('.', "").lowercase()]?.let { response.mimeType = it }
        return response
    }
}

private val readerMimeOverrides = mapOf(
    "epub" to "application/epub+zip",
    "fb2" to "application/x-fictionbook+xml",
)

private fun highlightsJson(highlights: List<Highlight>): String = JSONArray().apply {
    highlights.forEach { put(JSONObject().put("id", it.id.toString()).put("cfi", it.cfi).put("color", it.displayColor)) }
}.toString()

/** The reading-area colors a book can be shown in; matches `reader.js`'s `themes` map. */
private data class ReaderThemeOption(
    val key: String,
    val label: String,
    val background: Color,
    val onBackground: Color
)

private val readerThemeOptions = listOf(
    ReaderThemeOption("light", "Light", Color(0xFFFFFFFF), Color(0xFF1B1B1F)),
    ReaderThemeOption("sepia", "Sepia", Color(0xFFF4ECD8), Color(0xFF3B2F22)),
    ReaderThemeOption("dark", "Dark", Color(0xFF121212), Color(0xFFD6D6D6)),
    ReaderThemeOption("black", "Black", Color(0xFF000000), Color(0xFFCFCFCF)),
    ReaderThemeOption("forest", "Forest", Color(0xFF1B2A1E), Color(0xFFDBE8DB)),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EpubReaderScreen(
    bookId: Long,
    fileId: Long?,
    onBack: () -> Unit,
    vm: EpubReaderViewModel = hiltViewModel(key = "epub-$bookId-${fileId ?: 0}"),
) {
    val dark = isSystemInDarkTheme()
    LaunchedEffect(bookId, fileId) { vm.start(bookId, fileId, if (dark) "dark" else "light") }
    val state by vm.state.collectAsStateWithLifecycle()
    var chrome by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf<String?>(null) }
    // The top bar's overflow menu on narrow screens; held here so it pauses the auto-hide.
    var barMenu by remember { mutableStateOf(false) }
    var pageLoaded by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Measured from Compose's own layout, not read from the page's
    // window.innerWidth/innerHeight: on-device testing found the WebView
    // reporting a real width but an exact zero height on first layout, and
    // the DOM 'resize' event never firing even on a genuine on-screen size
    // change (rotation) -- so the page's self-reported size can't be trusted
    // for either the initial open or a later resize.
    var webViewSizePx by remember { mutableStateOf<IntSize?>(null) }
    var opened by remember { mutableStateOf(false) }
    val density = LocalDensity.current.density
    val view = LocalView.current
    val context = LocalContext.current
    val exit = { vm.exit(onBack) }
    BackHandler { if (state.selection != null) vm.clearSelection() else exit() }
    VolumeKeyPaging(vm.volumeKeys) { forward -> if (forward) vm.next() else vm.prev() }
    KeepScreenOn(vm.keepScreenOn)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.foreground() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.background() }

    // The bars float over the text, so they close themselves after a few idle seconds. Any
    // interaction (a sheet or menu opening, a slider drag, a page turn) restarts the countdown.
    LaunchedEffect(chrome, sheet, barMenu, drag != null, state.cfi) {
        if (!chrome || sheet != null || barMenu || drag != null) return@LaunchedEffect
        delay(CHROME_AUTO_HIDE_MS)
        chrome = false
    }
    LaunchedEffect(chrome) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(
            WindowInsetsCompat.Type.systemBars()
        )
    }
    // The status bar and gesture nav bar are transparent and sit directly over
    // the page background (not over ReaderBar's own themed pill), so their
    // icon color needs to track whatever the reading theme actually shows,
    // not the app's own light/dark setting -- a light appearance (dark icons)
    // stayed on top of a black reading page otherwise.
    LaunchedEffect(state.theme) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val pageIsLight = state.theme == "light" || state.theme == "sepia"
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = pageIsLight
            isAppearanceLightNavigationBars = pageIsLight
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            (view.context as? Activity)?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }

    // Open the book once the page has loaded, the file is ready, and Compose
    // has reported a real (nonzero) size for the WebView -- opened is a
    // one-shot latch so a later size change (rotation) resizes the already-
    // open rendition below instead of re-running open() from scratch.
    LaunchedEffect(pageLoaded, state.fileUrl, webViewSizePx) {
        if (opened) return@LaunchedEffect
        val url = state.fileUrl ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
        val size = webViewSizePx?.takeIf { it.width > 0 && it.height > 0 } ?: return@LaunchedEffect
        opened = true
        // The VM's own cfi tracks every relocation since open(), so a reopen after the
        // WebView itself was torn down and rebuilt (e.g. a rotation the manifest's
        // configChanges doesn't cover) still lands on the current page, not the one the
        // book happened to be on when this screen first loaded.
        val cfi = (state.cfi ?: state.initialCfi)?.let { JSONObject.quote(it) } ?: "null"
        val widthCss = (size.width / density).toInt()
        val heightCss = (size.height / density).toInt()
        webView?.evaluateJavascript(
            guardedEval(
                "reader.open(${JSONObject.quote(url)}, $cfi, ${JSONObject.quote(state.theme)}, " +
                        "${state.fontPct}, ${JSONObject.quote(state.font)}, ${state.linePct}, $widthCss, $heightCss)",
            ),
            null,
        )
    }
    // A later size change (rotation, split-screen, a fold/unfold): resize the
    // already-open rendition directly rather than relying on the page's own
    // (confirmed unreliable in this WebView) resize handling.
    LaunchedEffect(webViewSizePx) {
        if (!opened) return@LaunchedEffect
        val size = webViewSizePx?.takeIf { it.width > 0 && it.height > 0 } ?: return@LaunchedEffect
        val widthCss = (size.width / density).toInt()
        val heightCss = (size.height / density).toInt()
        webView?.evaluateJavascript(guardedEval("reader.resize($widthCss, $heightCss)"), null)
    }
    // The page keeps its own copy and redraws it on every chapter it shows.
    LaunchedEffect(opened, webView, state.highlights) {
        if (opened) webView?.evaluateJavascript(guardedEval("reader.setHighlights(${highlightsJson(state.highlights)})"), null)
    }
    LaunchedEffect(webView) {
        val w = webView ?: return@LaunchedEffect
        vm.commands.collect { w.evaluateJavascript(guardedEval(it), null) }
    }

    // The reading theme (light/sepia/dark/black/forest) only ever changes the
    // page background behind the WebView -- the chrome (bars, slider) always
    // takes the app's own light/dark setting, same as the mini player does,
    // per the user's own stated preference: "I think it looks better when
    // the controls match the main theme but the page can be different."
    val pageBackground =
        readerThemeOptions.firstOrNull { it.key == state.theme }?.background ?: Color.White
    Box(
        Modifier
            .fillMaxSize()
            .background(pageBackground)
    ) {
        when {
            state.loading -> LoadingState()
            state.error != null -> ErrorState(state.error!!, onRetry = { vm.retry() })
            else -> AndroidView(
                // systemBarsIgnoringVisibility keeps the padding constant while the bars are hidden,
                // so toggling the chrome never changes the measured size (and so never re-paginates).
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                    .padding(bottom = READER_FOOTER_HEIGHT)
                    .onSizeChanged { webViewSizePx = it },
                factory = { ctx ->
                    val loader = WebViewAssetLoader.Builder()
                        .setDomain(EpubReaderViewModel.ASSET_HOST)
                        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx))
                        .addPathHandler(
                            "/books/",
                            MimeCorrectingPathHandler(
                                WebViewAssetLoader.InternalStoragePathHandler(
                                    ctx,
                                    File(ctx.cacheDir, "books")
                                ), readerMimeOverrides
                            ),
                        )
                        .addPathHandler(
                            "/downloads/",
                            MimeCorrectingPathHandler(
                                WebViewAssetLoader.InternalStoragePathHandler(
                                    ctx,
                                    File(ctx.filesDir, "downloads")
                                ), readerMimeOverrides
                            ),
                        )
                        .build()
                    // Debug builds only: lets `chrome://inspect` on a connected computer attach
                    // to this WebView for live DOM/CSS inspection -- the actual iframe epub.js
                    // renders into, its size, and whether its body ever gets real content, none
                    // of which onConsoleMessage/onError can show since nothing here is throwing.
                    if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        // domStorageEnabled stays off: epub.js only touches localStorage/IndexedDB in
                        // its offline Store, which the reader does not use, and book content has no
                        // business persisting anything.
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        addJavascriptInterface(ReaderBridge(vm) { chrome = !chrome }, "Android")
                        webViewClient = object : WebViewClient() {
                            // Threat: book content is untrusted, and anything the asset loader does not
                            // serve would otherwise hit the real network (tracking beacons via CSS/img/
                            // font URLs). Refuse every request that is not on the asset origin.
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): WebResourceResponse? {
                                val url = request.url
                                if (url.scheme == "blob" || url.scheme == "data") return null
                                if (url.scheme == "https" && url.host == EpubReaderViewModel.ASSET_HOST) return loader.shouldInterceptRequest(
                                    url
                                )
                                return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    403,
                                    "Blocked",
                                    emptyMap(),
                                    null
                                )
                            }

                            // Threat: a <meta http-equiv=refresh>, link or script-free redirect in a
                            // chapter could navigate the page area to attacker content (in-app spoofing).
                            // The reader has no external-link mechanism, so every navigation off the
                            // asset origin is simply blocked.
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                val url = request.url
                                return !(url.scheme == "https" && url.host == EpubReaderViewModel.ASSET_HOST)
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                pageLoaded = true
                            }
                        }
                        // epub.js/JSZip errors and any other page console output are otherwise
                        // invisible: a book that fails to render leaves no trace anywhere.
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                Log.d(
                                    "EpubReader",
                                    "console: ${message.message()} (${message.sourceId()}:${message.lineNumber()})"
                                )
                                return true
                            }
                        }
                        loadUrl(EpubReaderViewModel.PAGE)
                        webView = this
                    }
                },
                onRelease = { view ->
                    // Stop the page's JS (e.g. locations.generate()) and drop the bridge's
                    // reference to the ViewModel; otherwise every visit leaks a live WebView.
                    view.stopLoading()
                    view.removeJavascriptInterface("Android")
                    view.destroy()
                    if (webView === view) webView = null
                },
            )
        }

        if (!chrome && !state.loading && state.error == null) {
            // Footer in the strip reserved under the page while the chrome is hidden: where you are, at a
            // glance. With the chrome shown the bottom bar carries the same info, so this would only ghost
            // behind it; the strip stays reserved (WebView padding) so nothing re-paginates.
            val footerColor =
                if (pageBackground.luminance() > 0.5f) Color(0xFF55555C) else Color(0xFFA8A8B0)
            val footer = listOf(
                state.chapter,
                state.pageLabel,
                "${state.percentage.toInt()}%"
            ).filter { it.isNotBlank() }.joinToString("  ·  ")
            Text(
                footer,
                color = footerColor,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .height(READER_FOOTER_HEIGHT),
            )
        }
        AnimatedVisibility(
            visible = chrome && !state.loading,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            ReaderBar(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 8.dp)
            ) {
                IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(
                        state.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.chapter.isNotBlank()) {
                        Text(
                            state.chapter,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                val here = state.bookmarks.any { it.cfi == state.cfi }
                IconButton(onClick = { if (!here) vm.addBookmark(); sheet = "bookmarks" }) {
                    Icon(
                        if (here) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        "Bookmarks",
                        tint = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
                // Four actions leave a narrow phone's title only a word or two, so below
                // COMPACT_BAR_WIDTH the two used least move into a menu.
                val compact = state.canHighlight && LocalConfiguration.current.screenWidthDp < COMPACT_BAR_WIDTH_DP
                if (state.canHighlight && !compact) {
                    IconButton(onClick = { sheet = "highlights" }) { Icon(Icons.Rounded.EditNote, "Highlights") }
                }
                IconButton(onClick = { sheet = "chapters" }) { Icon(Icons.AutoMirrored.Rounded.List, "Chapters") }
                if (compact) {
                    Box {
                        IconButton(onClick = { barMenu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                        DropdownMenu(expanded = barMenu, onDismissRequest = { barMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Highlights") },
                                leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
                                onClick = { barMenu = false; sheet = "highlights" },
                            )
                            DropdownMenuItem(
                                text = { Text("Display") },
                                leadingIcon = { Icon(Icons.Rounded.FormatSize, null) },
                                onClick = { barMenu = false; sheet = "display" },
                            )
                        }
                    }
                } else {
                    IconButton(onClick = { sheet = "display" }) { Icon(Icons.Rounded.FormatSize, "Display") }
                }
            }
        }
        AnimatedVisibility(
            visible = chrome && !state.loading && state.selection == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            ReaderBar(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp)
            ) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = vm::prev) {
                            Icon(
                                Icons.Rounded.ChevronLeft,
                                "Previous page"
                            )
                        }
                        Slider(
                            value = drag ?: (state.percentage / 100).toFloat().coerceIn(0f, 1f),
                            onValueChange = { drag = it },
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    contentDescription = "Reading position"
                                    stateDescription = listOf(
                                        "${(drag?.times(100) ?: state.percentage).toInt()}%",
                                        state.pageLabel
                                    ).filter { it.isNotBlank() }.joinToString(", ")
                                },
                            onValueChangeFinished = {
                                drag?.let { vm.goToPercentage(it * 100.0) }
                                drag = null
                            },
                        )
                        IconButton(onClick = vm::next) {
                            Icon(
                                Icons.Rounded.ChevronRight,
                                "Next page"
                            )
                        }
                    }
                    // The numbers sit under the slider so it gets the bar's full width.
                    // While dragging, the chapter and page it would land on replace the
                    // page label, live -- the same trickplay-style preview the
                    // comic/PDF reader's page slider shows, adapted for a book with no
                    // page images: an approximate chapter from the already-loaded TOC's
                    // order, and a "page" from epub.js's own ~1024-character locations
                    // (the same stand-in Kindle-style readers use for reflowable text).
                    // Both stay purely local to Kotlin -- no page round trip per drag frame.
                    val toc = state.toc
                    val total = state.totalLocations
                    val d = drag
                    val percent = "${((d?.times(100)) ?: state.percentage).toInt()}%"
                    val detail = if (d != null) {
                        val chapter = toc.takeIf { it.isNotEmpty() }
                            ?.let { it[(d * it.size).toInt().coerceIn(0, it.size - 1)].label }
                        val page = total?.takeIf { it > 0 }
                            ?.let { (d * it).toInt().coerceIn(0, it - 1) + 1 }
                        listOfNotNull(
                            chapter?.takeIf { it.isNotBlank() },
                            page?.let { p -> "p.$p${total.let { "/$it" }}" })
                    } else {
                        listOfNotNull(state.pageLabel.takeIf { it.isNotBlank() })
                    }
                    Text(
                        (detail + percent).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
        }
        if (state.selection != null) {
            SelectionBar(
                busy = state.highlightBusy,
                onHighlight = { vm.highlightSelection(withNote = false) },
                onNote = { vm.highlightSelection(withNote = true) },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 8.dp),
            )
        }
        if (state.exiting) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }
        }
        state.syncError?.let {
            MessageSnackbar(
                message = it,
                onDismiss = vm::clearSyncError,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
            )
        }
    }

    state.noteDraft?.let { draft ->
        HighlightDialog(
            title = "Add note",
            text = draft.text,
            position = draft.cfi,
            initialNote = "",
            busy = state.highlightBusy,
            error = state.highlightError,
            onSave = vm::saveNoteDraft,
            onDelete = null,
            onDismiss = vm::discardNoteDraft,
        )
    }
    state.highlights.firstOrNull { it.id == state.openHighlightId }?.let { h ->
        HighlightDialog(
            title = "Highlight",
            text = h.text,
            position = h.cfi ?: h.id.toString(),
            initialNote = h.note.orEmpty(),
            busy = state.highlightBusy,
            error = state.highlightError,
            onSave = { vm.saveNote(h.id, it) },
            onDelete = { vm.deleteHighlight(h.id) },
            onDismiss = { vm.openHighlight(null) },
        )
    }

    when (sheet) {
        "highlights" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            HighlightList(
                state.highlights,
                onOpen = { h -> h.cfi?.let { vm.goTo(it) }; sheet = null },
                onEdit = { h -> sheet = null; vm.openHighlight(h.id) },
            )
        }
        "chapters" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Text(
                "Chapters",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(24.dp, 8.dp)
            )
            if (state.toc.isEmpty()) {
                EmptyState("This book has no table of contents.", Modifier.height(200.dp))
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp)
                ) {
                    items(state.toc) { entry ->
                        Text(
                            entry.label.ifBlank { entry.href },
                            style = if (entry.depth == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (entry.label == state.chapter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.goTo(entry.href); sheet = null }
                                .padding(
                                    start = (24 + entry.depth * 16).dp,
                                    end = 24.dp,
                                    top = 12.dp,
                                    bottom = 12.dp
                                ),
                        )
                    }
                }
            }
        }

        "bookmarks" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Bookmarks",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { vm.addBookmark() },
                    enabled = state.cfi != null && state.bookmarks.none { it.cfi == state.cfi }) {
                    Text(
                        "Add here"
                    )
                }
            }
            if (state.bookmarks.isEmpty()) {
                EmptyState("No bookmarks in this book yet.", Modifier.height(200.dp))
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp)
                ) {
                    items(state.bookmarks, key = { it.id }) { b ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { b.cfi?.let { vm.goTo(it) }; sheet = null }
                                .padding(start = 24.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                b.title ?: "Bookmark",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(onClick = { vm.deleteBookmark(b) }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    "Delete"
                                )
                            }
                        }
                    }
                }
            }
        }

        "display" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(
                Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp)
            ) {
                Text(
                    "Display",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Text("Theme", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    readerThemeOptions.forEach { option ->
                        val selected = state.theme == option.key
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton
                                ) { vm.setTheme(option.key) }
                                .padding(4.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(option.background)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) Icon(
                                    Icons.Rounded.Check,
                                    null,
                                    tint = option.onBackground,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(option.label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Text size",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { vm.adjustFont(-10) },
                        enabled = state.fontPct > 70
                    ) { Text("A−") }
                    Text("${state.fontPct}%", style = MaterialTheme.typography.labelLarge)
                    TextButton(
                        onClick = { vm.adjustFont(10) },
                        enabled = state.fontPct < 200
                    ) { Text("A+") }
                }
                Spacer(Modifier.height(12.dp))
                Text("Font", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(6.dp))
                val fonts = listOf("book" to "Book's own", "serif" to "Serif", "sans" to "Sans")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    fonts.forEachIndexed { i, (key, label) ->
                        SegmentedButton(
                            selected = state.font == key,
                            onClick = { vm.setFont(key) },
                            shape = SegmentedButtonDefaults.itemShape(i, fonts.size),
                        ) { Text(label) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Line spacing",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { vm.adjustLine(-20) },
                        enabled = state.linePct > 100
                    ) { Text("−") }
                    Text(
                        if (state.linePct == 100) "Book's own" else "${state.linePct}%",
                        style = MaterialTheme.typography.labelLarge
                    )
                    TextButton(
                        onClick = { vm.adjustLine(20) },
                        enabled = state.linePct < 220
                    ) { Text("+") }
                }
            }
        }
    }
}
