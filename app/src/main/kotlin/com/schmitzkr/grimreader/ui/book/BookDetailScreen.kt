package com.schmitzkr.grimreader.ui.book

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.schmitzkr.grimreader.core.files.SafeFiles
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.core.model.BookFile
import com.schmitzkr.grimreader.core.model.FileReader
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.data.AuthRepository
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.DownloadStatus
import com.schmitzkr.grimreader.data.NetworkMonitor
import com.schmitzkr.grimreader.playback.PlayerController
import com.schmitzkr.grimreader.ui.adaptive.ReadableWidth
import com.schmitzkr.grimreader.ui.components.BookCover
import com.schmitzkr.grimreader.ui.components.ErrorState
import com.schmitzkr.grimreader.ui.components.GrimCard
import com.schmitzkr.grimreader.ui.components.LoadingState
import com.schmitzkr.grimreader.ui.components.MessageSnackbar
import com.schmitzkr.grimreader.ui.components.SectionLabel
import com.schmitzkr.grimreader.ui.formatBytes
import com.schmitzkr.grimreader.ui.friendlyError
import com.schmitzkr.grimreader.ui.sendErrorMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

private const val MESSAGE_FLASH_MS = 5_000L

sealed interface BookUiState {
    data object Loading : BookUiState
    data class Error(val message: String) : BookUiState
    data class Ready(val book: Book) : BookUiState
}

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val books: BooksRepository,
    val player: PlayerController,
    val downloads: DownloadManager,
    private val context: Context,
    private val auth: AuthRepository,
    private val network: NetworkMonitor,
    savedState: SavedStateHandle,
) : ViewModel() {
    val user = auth.currentUser

    /** True while a send is in flight; the button shows it and ignores taps. */
    val sending = MutableStateFlow(false)

    /** The one message on screen (a failed open, a send's outcome), shown in the snackbar. */
    val message = MutableStateFlow<String?>(null)

    fun clearMessage() {
        message.value = null
    }

    /** Shows [text] and takes it down again after a few seconds, unless something replaced it. */
    private fun flash(text: String) {
        message.value = text
        viewModelScope.launch {
            delay(MESSAGE_FLASH_MS)
            if (message.value == text) message.value = null
        }
    }

    fun sendToEreader(book: Book) {
        if (sending.value) return
        sending.value = true
        viewModelScope.launch {
            try {
                books.sendToEreader(book.id)
                flash("Queued for your eReader. Delivery can take a minute.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = sendErrorMessage(e)
            } finally {
                sending.value = false
            }
        }
    }

    /** The file being fetched for another app, while it is. */
    val opening = MutableStateFlow<Long?>(null)

    /**
     * For a format with no reader here (MOBI, AZW3, supplementary files):
     * fetch the file into the cache and hand it to whatever app can show it.
     */
    fun openWith(book: Book, file: BookFile) {
        if (opening.value != null) return
        opening.value = file.id
        viewModelScope.launch {
            runCatching {
                // Only fixed ebook/comic/text types may leave the app: the extension
                // is the server's word, and an APK here would reach the installer.
                val ext = SafeFiles.openableExtension(
                    file.extension ?: file.fileName?.substringAfterLast(
                        '.',
                        ""
                    )
                )
                val mime = ext?.let { SafeFiles.openableMime(it) }
                if (ext == null || mime == null) {
                    message.value =
                        "GrimReader won't open this kind of file (${file.extension ?: file.fileName ?: "unknown type"}) with another app."
                    return@runCatching
                }
                val dir = File(context.cacheDir, "share").apply { mkdirs() }
                val target = File(dir, "${book.id}-${file.id}.$ext")
                if (!target.exists() || target.length() == 0L) books.downloadToFile(
                    book,
                    file.id,
                    target
                )
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    target
                )
                val view = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(
                    Intent.createChooser(view, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { message.value = friendlyError(it) }
            opening.value = null
        }
    }

    private val bookId: Long = savedState.get<Long>("id") ?: -1L
    val state = MutableStateFlow<BookUiState>(BookUiState.Loading)

    init {
        load()
        viewModelScope.launch { books.progressChanged.collect { if (it == bookId) load(quiet = true) } }
    }

    fun coverUrl(book: Book): String =
        if (!network.isOnline.value) downloads.localCoverUri(book.id) ?: books.coverUrl(book)
        else books.coverUrl(book)

    fun fallbackCoverUrl(book: Book): String? =
        if (book.isAudiobook) books.fallbackCoverUrl(book) else null

    fun offlineCoverUrl(book: Book): String? = downloads.localCoverUri(book.id)

    fun load(quiet: Boolean = false) {
        // The Send button hangs on the user's permissions; a missed or stale fetch is retried with each page load.
        if (!quiet && network.isOnline.value) viewModelScope.launch { auth.refreshCurrentUser() }
        viewModelScope.launch {
            downloads.awaitReady()
            val local = downloads.record(bookId)?.book
            if (local != null) {
                // Show downloaded books immediately from disk only when nothing is on screen yet,
                // so a quiet reload (e.g. after "Mark finished") never reverts to the download-time record.
                if (state.value !is BookUiState.Ready) {
                    val localPct = books.localProgressPercentage(bookId)
                    state.value = BookUiState.Ready(
                        if (localPct != null) local.copy(readProgress = localPct) else local,
                    )
                }
                if (!network.isOnline.value) {
                    val current = state.value
                    if (current is BookUiState.Ready) {
                        val localPct = books.localProgressPercentage(bookId)
                        if (localPct != null) state.value =
                            BookUiState.Ready(current.book.copy(readProgress = localPct))
                    }
                    return@launch
                }
                runCatching { books.book(bookId) }
                    .onSuccess { fresh ->
                        val merged = books.localProgressPercentage(bookId)
                            ?.takeIf { fresh.readProgress == null }
                            ?.let { fresh.copy(readProgress = it) }
                            ?: fresh
                        state.value = BookUiState.Ready(merged)
                    }
                return@launch
            }
            if (!quiet) state.value = BookUiState.Loading
            runCatching { books.book(bookId) }
                .onSuccess { state.value = BookUiState.Ready(it) }
                .onFailure { if (!quiet) state.value = BookUiState.Error(friendlyError(it)) }
        }
    }

    fun toggleFinished(book: Book) {
        viewModelScope.launch {
            runCatching {
                books.updateReadStatus(
                    book.id,
                    if (book.isFinished) "UNREAD" else "READ"
                )
            }
                .onFailure {
                    if (it is CancellationException) throw it; message.value = friendlyError(it)
                }
        }
    }

    fun play(bookId: Long) = player.play(bookId)
}

@Composable
fun BookDetailScreen(
    bookId: Long,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenReader: (PageFormat) -> Unit,
    onOpenEpub: (Long?) -> Unit,
    vm: BookDetailViewModel = hiltViewModel(key = "book-$bookId"),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val playback by vm.player.state.collectAsStateWithLifecycle()
    val downloadStates by vm.downloads.state.collectAsStateWithLifecycle()
    // The progress notification needs the runtime permission on Android 13+; the download runs either way.
    var pendingDownload by remember { mutableStateOf<Long?>(null) }
    val askNotifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            pendingDownload?.let { vm.downloads.download(it) }
            pendingDownload = null
        }
    val context = LocalContext.current
    val startDownload: (Long) -> Unit = { id ->
        val needsAsk = Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
        if (needsAsk) {
            pendingDownload = id; askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else vm.downloads.download(id)
    }
    val opening by vm.opening.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val sending by vm.sending.collectAsStateWithLifecycle()
    val user by vm.user.collectAsStateWithLifecycle()
    var removeConfirm by remember { mutableStateOf<Long?>(null) }
    removeConfirm?.let { bytes ->
        com.schmitzkr.grimreader.ui.downloads.RemoveDownloadDialog(
            bytes,
            onConfirm = {
                (state as? BookUiState.Ready)?.let { vm.downloads.remove(it.book.id) }; removeConfirm =
                null
            },
            onDismiss = { removeConfirm = null },
        )
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Row(Modifier.padding(4.dp)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            }
            when (val s = state) {
                BookUiState.Loading -> LoadingState()
                is BookUiState.Error -> ErrorState(s.message, onRetry = { vm.load() })
                is BookUiState.Ready -> {
                    val book = s.book
                    val isCurrent = playback.bookId == book.id
                    ReadableWidth(maxWidth = 640.dp) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(start = 24.dp, end = 24.dp, bottom = 160.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            BookCover(
                                book, vm.coverUrl(book),
                                modifier = Modifier.width(if (book.isAudiobook) 220.dp else 180.dp),
                                cornerRadius = 16,
                                showProgress = false,
                                fallbackUrl = vm.fallbackCoverUrl(book),
                                offlineCoverUrl = vm.offlineCoverUrl(book),
                                downloaded = downloadStates[book.id]?.isDone == true,
                            )
                            Spacer(Modifier.height(20.dp))
                            Text(
                                book.title,
                                style = MaterialTheme.typography.headlineMedium,
                                textAlign = TextAlign.Center
                            )
                            book.displaySubtitle?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(4.dp))
                            }
                            if (book.authors.isNotEmpty()) {
                                Text(
                                    book.authors.joinToString(", "),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            book.narrator?.takeIf { it.isNotBlank() }?.let {
                                Text(
                                    "Read by $it",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            book.seriesName?.let { series ->
                                Text(
                                    buildString {
                                        append(series)
                                        book.seriesNumber?.let { n ->
                                            append(" #")
                                            append(
                                                if (n % 1.0 == 0.0) n.toInt()
                                                    .toString() else n.toString()
                                            )
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            val progress =
                                if (isCurrent && playback.durationMs > 0) playback.progress.toDouble()
                                else book.normalizedReadProgress
                            if (book.isFinished) {
                                Text(
                                    "Finished",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else if (progress != null && progress > 0) {
                                LinearProgressIndicator(
                                    progress = { progress.toFloat() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(MaterialTheme.shapes.extraSmall),
                                    drawStopIndicator = {},
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "${(progress * 100).toInt()}%${if (isCurrent && playback.playing) " · Now playing" else ""}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(20.dp))
                            // A softer container fill instead of the raw accent colour: this is the
                            // one large solid-fill element among otherwise-outlined controls on this
                            // screen, and the accent at full saturation with white/near-black text
                            // read as too stark against it (reported directly against the black
                            // reading theme, but the same raw-primary-as-large-background issue
                            // applies regardless of the app's own light/dark setting).
                            val ctaColors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            if (book.isAudiobook) {
                                Button(
                                    onClick = {
                                        if (isCurrent) onOpenPlayer() else {
                                            vm.play(book.id); onOpenPlayer()
                                        }
                                    },
                                    colors = ctaColors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(52.dp),
                                ) {
                                    Icon(
                                        if (isCurrent) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                                        null
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        if (isCurrent) "Open player" else if ((progress
                                                ?: 0.0) > 0
                                        ) "Continue" else "Listen"
                                    )
                                }
                            } else {
                                val pageFormat = PageFormat.entries.firstOrNull {
                                    book.primaryFileType == it.bookType || book.fileIdFor(it) != null
                                }
                                val hasEpub =
                                    book.primaryFileType == "EPUB" || book.files.any { it.bookType == "EPUB" }
                                val epubFile = book.files.firstOrNull { it.bookType == "EPUB" }
                                    ?: book.files.firstOrNull { it.bookType == "FB2" }
                                if (hasEpub || epubFile != null) {
                                    Button(
                                        onClick = { onOpenEpub(epubFile?.id) },
                                        colors = ctaColors,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.MenuBook, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            if ((progress
                                                    ?: 0.0) > 0
                                            ) "Continue reading" else "Read"
                                        )
                                    }
                                } else if (pageFormat != null) {
                                    Button(
                                        onClick = { onOpenReader(pageFormat) },
                                        colors = ctaColors,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.MenuBook, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            if ((progress
                                                    ?: 0.0) > 0
                                            ) "Continue reading" else "Read"
                                        )
                                    }
                                } else {
                                    val primary = book.files.firstOrNull { it.isPrimary }
                                        ?: book.files.firstOrNull()
                                    Button(
                                        onClick = { primary?.let { vm.openWith(book, it) } },
                                        enabled = primary != null && opening == null,
                                        colors = ctaColors,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (opening != null) "Fetching…" else "Open with another app")
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        noReaderExplainer(book.primaryFileType),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            // Audio, ebooks and comics alike can be kept on the device.
                            if (DownloadManager.kindOf(book) != null) {
                                Spacer(Modifier.height(10.dp))
                                val dl = downloadStates[book.id]
                                when {
                                    dl == null || dl.status == DownloadStatus.FAILED -> OutlinedButton(
                                        onClick = { startDownload(book.id) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Rounded.Download, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (dl == null) "Download for offline" else "Download failed · Retry")
                                    }

                                    dl.isActive -> OutlinedButton(onClick = {
                                        vm.downloads.cancel(
                                            book.id
                                        )
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Icon(Icons.Rounded.Close, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (dl.status == DownloadStatus.QUEUED) "Waiting… · Cancel" else "Downloading ${(dl.fraction * 100).toInt()}% · Cancel")
                                    }

                                    else -> OutlinedButton(
                                        onClick = { removeConfirm = dl.bytes },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Rounded.DownloadDone, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text("On this device · ${formatBytes(dl.bytes)} · Remove")
                                    }
                                }
                            }
                            // The server mails only the book's primary file, so a book whose primary
                            // file is the audio has nothing an eReader can take, even with an EPUB alongside.
                            if (user?.permissions?.mayEmailBooks == true && !book.isAudiobook && book.files.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = { vm.sendToEreader(book) },
                                    enabled = !sending,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Send, null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (sending) "Sending…" else "Send to eReader")
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { vm.toggleFinished(book) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Check, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (book.isFinished) "Mark unread" else "Mark finished")
                            }
                            if (book.files.size > 1) {
                                Spacer(Modifier.height(8.dp))
                                SectionLabel(
                                    "Files", Modifier
                                        .fillMaxWidth()
                                        .padding(0.dp)
                                )
                                GrimCard(Modifier.fillMaxWidth()) {
                                    Column {
                                        book.files.forEachIndexed { i, file ->
                                            if (i > 0) HorizontalDivider()
                                            FileRow(
                                                file = file,
                                                busy = opening == file.id,
                                                onOpen = {
                                                    when (file.reader) {
                                                        FileReader.AUDIO -> {
                                                            vm.play(book.id); onOpenPlayer()
                                                        }

                                                        FileReader.EPUB -> onOpenEpub(file.id)
                                                        FileReader.PDF -> onOpenReader(PageFormat.PDF)
                                                        FileReader.CBX -> onOpenReader(PageFormat.CBX)
                                                        null -> vm.openWith(book, file)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            book.description?.takeIf { it.isNotBlank() }?.let { description ->
                                Spacer(Modifier.height(8.dp))
                                SectionLabel(
                                    "About", Modifier
                                        .fillMaxWidth()
                                        .padding(0.dp)
                                )
                                Text(
                                    plainText(description),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            val facts = listOfNotNull(
                                book.pageCount?.let { "$it pages" },
                                book.publishedDate?.take(4),
                                book.publisher?.takeIf { it.isNotBlank() },
                                book.language?.takeIf { it.isNotBlank() }?.uppercase(),
                                book.libraryName?.takeIf { it.isNotBlank() },
                            )
                            if (facts.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    facts.joinToString("  ·  "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            if (book.categories.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    horizontalArrangement = Arrangement.Center,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        book.categories.joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        message?.let {
            MessageSnackbar(
                message = it,
                onDismiss = vm::clearMessage,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun FileRow(file: BookFile, busy: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                file.displayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                listOfNotNull(
                    file.bookType ?: file.extension?.uppercase(),
                    if (file.isPrimary) "primary" else null,
                    if (!file.isBook) "supplementary" else null,
                    file.fileSizeKb?.let { formatBytes(it * 1024) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onOpen, enabled = !busy) {
            Text(
                when {
                    busy -> "Fetching…"
                    file.reader == FileReader.AUDIO -> "Listen"
                    file.reader != null -> "Read"
                    else -> "Open with…"
                },
            )
        }
    }
}

private fun noReaderExplainer(type: String?): String = when (type) {
    "MOBI", "AZW3" -> "GrimReader has no $type reader yet. Open it with another app, or ask your server admin to add an EPUB copy of this book."
    null -> "This book has no readable file."
    else -> "GrimReader has no $type reader yet. Open it with another app instead."
}

/** Descriptions arrive as HTML from most metadata sources. */
private fun plainText(html: String): String =
    android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_COMPACT).toString().trim()
