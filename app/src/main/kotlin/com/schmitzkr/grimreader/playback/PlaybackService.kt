package com.schmitzkr.grimreader.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.core.os.bundleOf
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.schmitzkr.grimreader.MainActivity
import com.schmitzkr.grimreader.core.model.AudiobookProgress
import com.schmitzkr.grimreader.core.playback.audiobookPercentage
import com.schmitzkr.grimreader.core.playback.trackRelativeMs
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.ClientHolder
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.ProgressLoad
import com.schmitzkr.grimreader.data.ProgressSyncGate
import com.schmitzkr.grimreader.data.RemoteProgress
import com.schmitzkr.grimreader.data.RemoteResolution
import androidx.media3.datasource.DefaultDataSource
import android.net.Uri
import com.schmitzkr.grimreader.data.SessionKind
import com.schmitzkr.grimreader.data.SessionRepository
import com.schmitzkr.grimreader.data.Settings
import com.schmitzkr.grimreader.ui.formatClock
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

/**
 * The one player, as a media session the system, Android Auto and the app
 * all drive. A book is loaded by setting `book:<id>` as the media item; the
 * service resolves it to its stream or tracks and the saved position.
 *
 * Progress goes to the server every five seconds while playing and on every
 * pause, stop, finish or switch, with the book-wide absolute position the
 * server expects even on a folder-based book.
 *
 * Which player callback owns which side effect (all on the main thread):
 *  - `playWhenReady` false is the user's pause (or focus loss / unplugged
 *    headphones): it records the pause for auto-rewind, ends the listening
 *    session and saves. `playWhenReady` true consumes the pause record.
 *  - `isPlaying` only drives the save ticker and opens a session once audio
 *    actually flows; it also flips on a rebuffer or seek, which is neither a
 *    pause nor a session end.
 *  - A media item transition to another book ends that book's session at
 *    its own last snapshot. `STATE_ENDED`/`STATE_IDLE` (finish, stop) end
 *    the session and save.
 * Per-book state is keyed by the book it was recorded for ([Pause]) or by
 * the session's own book ([endSession]) and is never applied to another.
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject lateinit var books: BooksRepository
    @Inject lateinit var clients: ClientHolder
    @Inject lateinit var settings: Settings
    @Inject lateinit var sessions: SessionRepository
    @Inject lateinit var downloads: DownloadManager

    private lateinit var player: ExoPlayer
    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null
    /** Main thread only: when the book now loaded was paused, for auto-rewind on resume. */
    private var pause: Pause? = null
    private var lastSavedBookId: Long? = null
    /** Main thread only: the newest position seen, for closing a session after the player has moved on. */
    private var lastSnapshot: ProgressSnapshot? = null
    /** Main thread only: holds saves while a slow server progress check finishes for [syncBookId]. */
    private var syncBookId: Long? = null
    private var syncGate = ProgressSyncGate<ProgressSnapshot>()
    private var remoteProgressJob: Job? = null
    private var openedPositionMs: Long = 0L

    /** Main thread only: the book whose saved speed is being applied before its items are current. */
    private var applyingSpeedForBookId: Long? = null

    override fun onCreate() {
        super.onCreate()
        val callFactory = okhttp3.Call.Factory { request -> clients.current().okHttp.newCall(request) }
        // DefaultDataSource keeps file:// for downloads and hands http(s) to OkHttp.
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(DefaultDataSource.Factory(this, OkHttpDataSource.Factory(callFactory)))
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            .build()
        player.addListener(PlayerEvents())

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .setBitmapLoader(AuthBitmapLoader(this, clients))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing when the app is swiped away; stop only if paused.
        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        ticker?.cancel()
        remoteProgressJob?.cancel()
        // Read the player here on Main; the post outlives this scope.
        endSession()
        snapshotProgress()?.let { snapshot ->
            val toSave = if (snapshot.bookId == syncBookId) {
                if (kotlin.math.abs(snapshot.progress.positionMs - openedPositionMs) >= AUDIO_MOVED_THRESHOLD_MS) {
                    syncGate.markUserMoved()
                }
                syncGate.onStopOrExit(snapshot)
            } else {
                snapshot
            }
            if (toSave != null) postProgress(toSave, sessionEnded = true, ioScope = detachedIo)
        }
        session?.run {
            player.release()
            release()
            session = null
        }
        scope.cancel()
        super.onDestroy()
    }

    // ── Resolving books ───────────────────────────────────────────────────

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        /**
         * The session is exported, so only the app itself, the media
         * notification, Android Auto (and its companion) and system-trusted
         * controllers (lock screen, Bluetooth, assistant) may connect. Any
         * other app is rejected before it can browse or drive playback.
         */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult =
            if (isTrusted(session, controller)) MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            else MediaSession.ConnectionResult.reject()

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            if (!isTrusted(session, browser)) {
                Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            } else {
                Futures.immediateFuture(LibraryResult.ofItem(folderItem(ID_ROOT, "GrimReader"), params))
            }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
            if (!isTrusted(session, browser)) return@future LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
            runCatching { ImmutableList.copyOf(children(parentId)) }
                .map { LibraryResult.ofItemList(it, params) }
                .getOrElse { LibraryResult.ofError(SessionError.ERROR_UNKNOWN) }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future(Dispatchers.IO) {
            if (!isTrusted(session, browser)) return@future LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
            val id = bookIdOf(mediaId)
            if (id == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            else runCatching { books.book(id) }
                .map { LibraryResult.ofItem(bookEntryItem(it, books.coverUrl(it)), null) }
                .getOrElse { LibraryResult.ofError(SessionError.ERROR_UNKNOWN) }
        }

        /** `book:<id>` becomes the stream or tracks plus the saved position. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> {
            // The app's own controller only ever sends a bare `book:<id>`. A URI
            // would be fetched with the session's credentials, so anything else
            // (a foreign URI, another id scheme, a queue) is refused.
            if (mediaItems.size != 1 || !isPlainBookRequest(mediaItems.first())) {
                return Futures.immediateFailedFuture(UnsupportedOperationException("Only book media ids can be played"))
            }
            val bookId = bookIdOf(mediaItems.first().mediaId)
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("Only book media ids can be played"))
            // Still on the main thread, before anything else: the switch has
            // begun, so the previous book's pause must not rewind its item when
            // the play() that follows this request lands there first.
            pause = null
            return scope.future(Dispatchers.IO) {
                try {
                    resolveBook(bookId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The player keeps its items, so the controller cannot see
                    // this from the player alone; tell it the book is not coming.
                    Log.w(TAG, "Loading book $bookId failed", e)
                    scope.launch {
                        session?.broadcastCustomCommand(
                            SessionCommand(LoadFailed.ACTION, Bundle.EMPTY),
                            bundleOf(LoadFailed.BOOK_ID to bookId, LoadFailed.MESSAGE to loadFailureMessage(e)),
                        )
                    }
                    throw e
                }
            }
        }

        /** IO: the previous book's position goes out, then the new one's items and start position come back. */
        private suspend fun resolveBook(bookId: Long): MediaItemsWithStartPosition {
            saveProgress(sessionEnded = true)
            downloads.awaitReady()
            // A downloaded book plays from disk with no network at all.
            val local = downloads.record(bookId)
            val book = local?.book ?: books.book(bookId)
            val info = local?.info ?: books.audiobookInfo(bookId)
            val progressLoad = runCatching {
                books.loadAudiobookProgress(bookId, preferLocal = local != null, remoteScope = scope)
            }.getOrElse {
                if (it is CancellationException) throw it
                ProgressLoad(null)
            }
            val progress = progressLoad.initial
            val pendingRemote = progressLoad.pendingRemote
            fun fileUrl(file: java.io.File?): String? = file?.let { Uri.fromFile(it).toString() }
            val items = playableItems(
                book, info,
                // A downloaded ebook's saved cover is not the listening art.
                coverUrl = (if (local?.info != null) fileUrl(downloads.localCover(bookId)) else null)
                    ?: books.listeningCoverUrl(book),
                streamUrl = (if (local != null) fileUrl(downloads.localAudio(bookId, null)) else null) ?: books.streamUrl(bookId),
                trackUrl = { i -> (if (local != null) fileUrl(downloads.localAudio(bookId, i)) else null) ?: books.trackStreamUrl(bookId, i) },
            )
            val (index, position) = startPositionFor(info, items.size, progress)
            val speed = settings.speedFor(bookId)
            withContext(Dispatchers.Main.immediate) {
                remoteProgressJob?.cancel()
                syncBookId = bookId
                openedPositionMs = progress?.positionMs ?: 0L
                syncGate = ProgressSyncGate(waitingForRemote = pendingRemote != null)
                if (pendingRemote != null) {
                    remoteProgressJob = scope.launch {
                        val remote = runCatching { pendingRemote.await() }.getOrElse {
                            if (it is CancellationException) throw it
                            RemoteProgress.Unreachable
                        }
                        if (player.currentMediaItem?.bookId != bookId) return@launch
                        val current = snapshotProgress()
                        if (current != null && kotlin.math.abs(current.progress.positionMs - openedPositionMs) >= AUDIO_MOVED_THRESHOLD_MS) {
                            syncGate.markUserMoved()
                        }
                        val mapped: RemoteProgress<ProgressSnapshot> = when (remote) {
                            is RemoteProgress.Found -> RemoteProgress.Found(ProgressSnapshot(bookId, remote.value, current?.bookFileId))
                            RemoteProgress.None -> RemoteProgress.None
                            RemoteProgress.Unreachable -> RemoteProgress.Unreachable
                        }
                        val initialSnapshot = progress?.let { ProgressSnapshot(bookId, it, current?.bookFileId) }
                        when (val res = syncGate.onRemoteResolved(mapped, initialSnapshot) { a, b ->
                            kotlin.math.abs((a?.progress?.positionMs ?: 0L) - b.progress.positionMs) < AUDIO_MOVED_THRESHOLD_MS
                        }) {
                            is RemoteResolution.Jump -> {
                                val (targetIndex, targetPos) = startPositionFor(info, player.mediaItemCount, res.target.progress)
                                openedPositionMs = res.target.progress.positionMs
                                player.seekTo(targetIndex, targetPos)
                            }
                            is RemoteResolution.Flush -> postProgress(res.value, sessionEnded = false)
                            RemoteResolution.Ready -> {}
                        }
                    }
                }
            }
            scope.launch {
                // The new book's items are not current yet; keep the listener from
                // saving this speed against the previous book.
                applyingSpeedForBookId = bookId
                try { player.setPlaybackSpeed(speed) } finally { applyingSpeedForBookId = null }
            }
            return MediaItemsWithStartPosition(items, index, position)
        }

        private fun startPositionFor(info: com.schmitzkr.grimreader.core.model.AudiobookInfo, itemCount: Int, progress: AudiobookProgress?): Pair<Int, Long> {
            if (progress == null || itemCount <= 0) return 0 to 0L
            return if (info.folderBased && info.tracks.isNotEmpty()) {
                val trackIndex = progress.trackIndex
                    ?: info.tracks.lastOrNull { it.cumulativeStartMs <= progress.positionMs }?.index
                    ?: 0
                val clamped = trackIndex.coerceIn(0, itemCount - 1)
                val pos = progress.trackPositionMs
                    ?: trackRelativeMs(progress.positionMs, clamped, info.tracks, folderBased = true)
                clamped to pos
            } else {
                0 to progress.positionMs
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            if (mediaItems.all { isPlainBookRequest(it) }) Futures.immediateFuture(mediaItems)
            else Futures.immediateFailedFuture(UnsupportedOperationException("Only book media ids can be added"))
    }

    /** A `book:<id>` request carrying no URI of its own. */
    private fun isPlainBookRequest(item: MediaItem): Boolean =
        item.localConfiguration == null && bookIdOf(item.mediaId) != null

    private fun isTrusted(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName ||
            session.isMediaNotificationController(controller) ||
            session.isAutomotiveController(controller) ||
            session.isAutoCompanionController(controller) ||
            controller.isTrusted

    /** The Android Auto browse tree. */
    private suspend fun children(parentId: String): List<MediaItem> = when {
        parentId == ID_ROOT -> listOf(
            folderItem(ID_CONTINUE, "Continue listening"),
            folderItem(ID_LIBRARIES, "Libraries"),
        )
        parentId == ID_CONTINUE -> books.continueListening().map { bookEntryItem(it, books.coverUrl(it)) }
        parentId == ID_LIBRARIES -> books.libraries().map { folderItem(libraryMediaId(it.id), it.name) }
        parentId.startsWith("library:") -> {
            val id = libraryIdOf(parentId) ?: return emptyList()
            books.libraryBooks(id, fileTypes = listOf("AUDIOBOOK"), sort = "title", dir = "asc")
                .map { bookEntryItem(it, books.coverUrl(it)) }
        }
        else -> emptyList()
    }

    // ── Progress ──────────────────────────────────────────────────────────

    private inner class PlayerEvents : Player.Listener {
        /** Audio flowing or not: the ticker, and a session once sound actually starts. A rebuffer or seek changes nothing else. */
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                startTicker()
                beginSession()
            } else {
                stopTicker()
            }
        }

        /** The user's intent to play or not: pause side effects live here, whatever the buffer is doing. */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                val p = pause ?: return
                pause = null
                scope.launch { autoRewind(p) }
            } else {
                pause = player.currentMediaItem?.bookId?.let { Pause(it, Instant.now()) }
                endSession()
                scope.launch { saveProgress(sessionEnded = true) }
            }
        }

        /** Another book's item is current (or none): the running session was that other book's and ends at its own position. */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val running = sessions.current(SessionKind.AUDIO) ?: return
            if (mediaItem?.bookId != running.bookId) {
                endSession()
                if (player.isPlaying) beginSession()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Finished, or stopped (stop() keeps the items and position, so the save is the real one).
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                stopTicker()
                endSession()
                scope.launch { saveProgress(sessionEnded = true) }
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            val bookId = player.currentMediaItem?.bookId ?: return
            val applyingFor = applyingSpeedForBookId
            if (applyingFor != null && applyingFor != bookId) return
            scope.launch(Dispatchers.IO) { settings.rememberSpeed(bookId, playbackParameters.speed) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK && player.currentMediaItem?.bookId == syncBookId) {
                syncGate.markUserMoved()
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Log.w(TAG, "Playback error", error)
        }
    }

    private data class Pause(val bookId: Long, val at: Instant)

    /** Backs up a little on resume, more the longer the pause lasted; only the book that was paused. */
    private suspend fun autoRewind(paused: Pause) {
        if (!settings.autoRewind.first()) return
        if (player.currentMediaItem?.bookId != paused.bookId) return
        val back = autoRewindFor(Duration.between(paused.at, Instant.now()))
        if (back.isZero) return
        val target = player.currentPosition - back.toMillis()
        if (target > 0 || player.currentMediaItemIndex == 0) {
            player.seekTo(maxOf(0L, target))
        } else {
            // Cross into the previous track.
            val prev = player.currentMediaItemIndex - 1
            val prevDuration = player.getMediaItemAt(prev).mediaMetadata.extras
                ?.getLong(Extras.TRACK_DURATION_MS, 0L) ?: 0L
            player.seekTo(prev, maxOf(0L, prevDuration + target))
        }
    }

    // ── Listening sessions (Main thread: they read the player) ────────────

    private fun beginSession() {
        val s = snapshotProgress() ?: return
        val running = sessions.current(SessionKind.AUDIO)
        // Another book's session is still open: close it at its own last position, before this snapshot replaces it.
        if (running != null && running.bookId != s.bookId) endSession()
        lastSnapshot = s
        if (running?.bookId == s.bookId) return
        sessions.begin(SessionKind.AUDIO, s.bookId, "AUDIOBOOK", s.progress.percentage, formatClock(s.progress.positionMs))
    }

    /**
     * Ends the running session at the newest position seen for its own
     * book: the player's, if it is still on that book, else the last
     * snapshot taken before it moved on. A snapshot of another book is
     * never used; with none at all the session ends where it began.
     */
    private fun endSession() {
        val running = sessions.current(SessionKind.AUDIO) ?: return
        val at = listOfNotNull(snapshotProgress(), lastSnapshot).firstOrNull { it.bookId == running.bookId }
        if (at != null) sessions.end(SessionKind.AUDIO, at.progress.percentage, formatClock(at.progress.positionMs))
        else sessions.end(SessionKind.AUDIO, running.startProgress, running.startLocation)
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(SAVE_INTERVAL_MS)
                saveProgress(sessionEnded = false)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private data class ProgressSnapshot(val bookId: Long, val progress: AudiobookProgress, val bookFileId: Long?)

    /** Main thread only: the player may only be read there. */
    private fun snapshotProgress(): ProgressSnapshot? {
        val item = player.currentMediaItem ?: return null
        val bookId = item.bookId ?: return null
        val position = player.currentPosition.coerceAtLeast(0L)
        val absolute = item.absolutePositionMs(position)
        val total = item.totalDurationMs.takeIf { it > 0 } ?: player.duration.coerceAtLeast(0L)
        return ProgressSnapshot(
            bookId = bookId,
            progress = AudiobookProgress(
                positionMs = absolute,
                trackIndex = if (item.isFolderBased) item.trackIndex else null,
                trackPositionMs = if (item.isFolderBased) position else null,
                percentage = audiobookPercentage(absolute, total),
            ),
            bookFileId = item.bookFileId,
        )
    }

    private fun postProgress(s: ProgressSnapshot, sessionEnded: Boolean, ioScope: CoroutineScope = scope) {
        ioScope.launch(Dispatchers.IO) {
            runCatching { books.saveAudiobookProgress(s.bookId, s.progress, s.bookFileId) }
                .onSuccess {
                    // The first save after a load flips the server's status to
                    // READING, which is what Continue Listening is built on.
                    if (sessionEnded || lastSavedBookId != s.bookId) {
                        lastSavedBookId = s.bookId
                        books.notifyProgressChanged(s.bookId)
                    }
                }
                .onFailure { Log.w(TAG, "Progress save failed", it) }
        }
    }

    /** Safe from any thread: hops to Main for the read, posts on IO. */
    private suspend fun saveProgress(sessionEnded: Boolean) {
        val toSave = withContext(Dispatchers.Main.immediate) {
            val snapshot = snapshotProgress()?.also { lastSnapshot = it } ?: return@withContext null
            if (snapshot.bookId == syncBookId) {
                val isUserMove = kotlin.math.abs(snapshot.progress.positionMs - openedPositionMs) >= AUDIO_MOVED_THRESHOLD_MS
                if (sessionEnded) {
                    remoteProgressJob?.cancel()
                    if (isUserMove) syncGate.markUserMoved()
                    syncGate.onStopOrExit(snapshot)
                } else {
                    if (syncGate.onPositionChanged(snapshot, isUserMove)) snapshot else null
                }
            } else {
                snapshot
            }
        } ?: return
        postProgress(toSave, sessionEnded)
    }

    companion object {
        private const val TAG = "PlaybackService"
        const val SKIP_MS = 30_000L
        private const val SAVE_INTERVAL_MS = 5_000L
        private const val AUDIO_MOVED_THRESHOLD_MS = 5_000L

        /** For the one save that must outlive the service. */
        private val detachedIo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** How far to back up on resume after [paused]: nothing for a blink, more after a long break. */
fun autoRewindFor(paused: Duration): Duration = when {
    paused < Duration.ofSeconds(10) -> Duration.ZERO
    paused < Duration.ofMinutes(1) -> Duration.ofSeconds(5)
    paused < Duration.ofMinutes(10) -> Duration.ofSeconds(15)
    else -> Duration.ofSeconds(30)
}
