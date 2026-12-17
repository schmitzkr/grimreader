package com.schmitzkr.grimreader.data

import android.content.Context
import android.util.Log
import com.schmitzkr.grimreader.core.api.LocalProgress
import com.schmitzkr.grimreader.core.api.SaveOutcome
import com.schmitzkr.grimreader.core.api.parseProgressPercentage
import com.schmitzkr.grimreader.core.api.progressKey
import com.schmitzkr.grimreader.core.api.saveOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every position the app has saved or loaded, one per book and kind, in
 * a small JSON file. A save lands here first and stays [LocalProgress.pending]
 * until the server answers for it; pending saves are pushed again at launch
 * and sign-in, after each successful save, and on every load. A save the
 * server refuses outright (see [saveOutcome]) is settled too, so it is never
 * sent again and no longer beats the server's copy; it only stands in for
 * an offline open until the next load or save replaces it.
 */
@Singleton
class ProgressStore internal constructor(
    private val fileProvider: () -> File,
    private val isSignedIn: () -> Boolean,
    private val isConfigured: () -> Boolean,
    private val isOnline: () -> Boolean,
    private val onStart: (CoroutineScope, suspend () -> Unit) -> Unit,
    private val pushBody: suspend (Long, JsonObject) -> SaveOutcome,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val savePushWaitMs: Long = SAVE_PUSH_WAIT_MS,
    private val logWarn: (String, Throwable?) -> Unit = { msg, err ->
        if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
    },
) {
    @Inject
    constructor(
        context: Context,
        clients: ClientHolder,
        auth: AuthRepository,
        network: NetworkMonitor,
    ) : this(
        fileProvider = { File(context.filesDir, "progress-store.json") },
        isSignedIn = { auth.state.value is AppState.SignedIn },
        isConfigured = { clients.isConfigured },
        isOnline = { network.isOnline.value },
        onStart = { scope, retry ->
            scope.launch { auth.currentUser.filterNotNull().collect { retry() } }
            scope.launch { network.networkChanged.collect { if (auth.state.value is AppState.SignedIn) retry() } }
        },
        pushBody = { bookId, body -> pushToServer(clients, bookId, body) },
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), LocalProgress.serializer())
    private val lock = Mutex()
    private val syncLock = Mutex()
    private val bookPushLocks = ConcurrentHashMap<Long, Mutex>()
    private var cache: MutableMap<String, LocalProgress>? = null
    private val file get() = fileProvider()

    /** Called once from the Application. */
    fun start() {
        onStart(scope) { retryPending() }
    }

    suspend fun get(kind: String, bookId: Long): LocalProgress? = lock.withLock { entries()[progressKey(kind, bookId)] }

    /** The newest locally saved 0–100 percentage for [bookId] across all kinds, or null if none. */
    suspend fun percentageFor(bookId: Long): Double? {
        val newest = lock.withLock {
            entries().values.filter { it.bookId == bookId }.maxByOrNull { it.updatedAt }
        } ?: return null
        return parseProgressPercentage(newest.kind, newest.body, json)
    }

    suspend fun put(kind: String, bookId: Long, body: JsonObject, pending: Boolean) = lock.withLock {
        // A reader or the player closing after a sign-out still saves once;
        // nothing of that account may land here for the next one.
        if (!isSignedIn()) return@withLock
        entries()[progressKey(kind, bookId)] = LocalProgress(bookId, kind, body, System.currentTimeMillis(), pending)
        persist()
    }

    /** Drops every saved and remembered position; for a sign-out or server change. */
    suspend fun clear() = lock.withLock {
        entries().clear()
        persist()
    }

    /** Ends the pending state of [body] once the server has answered for it, accepted or refused. */
    private suspend fun settle(kind: String, bookId: Long, body: JsonObject) = lock.withLock {
        val key = progressKey(kind, bookId)
        val current = entries()[key] ?: return@withLock
        // A newer pending save may have landed meanwhile; leave that one pending.
        if (current.body == body) {
            entries()[key] = current.copy(pending = false)
            persist()
        }
    }

    /**
     * Pushes the newest pending body for ([kind], [bookId]), serialised per
     * book so an older request can never overtake a newer one. Repeats if a
     * newer save landed while the push was in flight; stops on a retryable
     * failure. Returns the last [SaveOutcome], or null if nothing was pending.
     */
    private suspend fun pushLatest(kind: String, bookId: Long): SaveOutcome? =
        bookPushLocks.computeIfAbsent(bookId) { Mutex() }.withLock {
            var lastOutcome: SaveOutcome? = null
            while (true) {
                if (!isConfigured() || !isOnline()) break
                val current = lock.withLock { entries()[progressKey(kind, bookId)] }
                if (current == null || !current.pending) break
                val outcome = pushBody(bookId, current.body)
                lastOutcome = outcome
                if (outcome == SaveOutcome.RETRY) break
                settle(kind, bookId, current.body)
            }
            lastOutcome
        }

    /** Pushes every pending save; the ones the server could not answer stay pending. */
    suspend fun retryPending() {
        if (!isConfigured() || !isOnline()) return
        if (!syncLock.tryLock()) return
        try {
            val pending = lock.withLock { entries().values.filter { it.pending }.map { it.kind to it.bookId } }
            for ((kind, bookId) in pending) {
                pushLatest(kind, bookId)
            }
        } finally {
            syncLock.unlock()
        }
    }

    fun retryPendingLater() {
        if (!isOnline()) return
        scope.launch { retryPending() }
    }

    /**
     * Local first: the body is stored pending on disk immediately, then pushed
     * on the store's own IO scope. While online, awaits the push briefly so a
     * fast server sees the update before the caller refreshes other screens;
     * when offline or unreachable, returns promptly while the pending copy
     * stays safely queued for retry.
     */
    suspend fun save(kind: String, bookId: Long, body: JsonObject): Boolean {
        put(kind, bookId, body, pending = true)
        if (!isOnline()) return false
        val accepted = AtomicBoolean(false)
        val job = scope.launch {
            val outcome = pushLatest(kind, bookId)
            if (outcome == SaveOutcome.ACCEPTED) {
                accepted.set(true)
                retryPendingLater()
            }
        }
        withTimeoutOrNull(savePushWaitMs) { job.join() }
        return accepted.get()
    }

    /**
     * Remembers what the server said so a later offline load has something
     * to open at; null means the server has no position, so the remembered
     * one goes too. A pending save is left alone either way.
     */
    suspend fun remember(kind: String, bookId: Long, serverBody: JsonObject?) {
        val current = get(kind, bookId)
        if (current?.pending == true) return
        if (serverBody != null) put(kind, bookId, serverBody, pending = false) else forget(kind, bookId)
    }

    private suspend fun forget(kind: String, bookId: Long) = lock.withLock {
        if (entries().remove(progressKey(kind, bookId)) != null) persist()
    }

    private suspend fun entries(): MutableMap<String, LocalProgress> {
        cache?.let { return it }
        val loaded = withContext(ioDispatcher) {
            runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyMap() }
                .getOrDefault(emptyMap())
        }
        return loaded.toMutableMap().also { cache = it }
    }

    private suspend fun persist() {
        val snapshot = cache?.toMap() ?: return
        withContext(ioDispatcher) {
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(json.encodeToString(serializer, snapshot))
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                logWarn("Could not replace the progress store", e)
            }
        }
    }

    companion object {
        private const val TAG = "ProgressStore"
        private const val SAVE_PUSH_WAIT_MS = 1_500L

        /** Sends one body; a transport failure counts as a retry, never as an answer. */
        private suspend fun pushToServer(clients: ClientHolder, bookId: Long, body: JsonObject): SaveOutcome = try {
            saveOutcome(clients.current().api.updateProgress(bookId, body)).also {
                if (it == SaveOutcome.REJECTED) Log.w(TAG, "Progress save for book $bookId refused by the server, not retried")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Progress save failed, kept pending", e)
            SaveOutcome.RETRY
        }
    }
}
