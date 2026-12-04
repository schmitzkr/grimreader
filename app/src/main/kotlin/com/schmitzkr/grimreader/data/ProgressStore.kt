package com.schmitzkr.grimreader.data

import android.content.Context
import android.util.Log
import com.schmitzkr.grimreader.core.api.LocalProgress
import com.schmitzkr.grimreader.core.api.SaveOutcome
import com.schmitzkr.grimreader.core.api.parseProgressPercentage
import com.schmitzkr.grimreader.core.api.progressKey
import com.schmitzkr.grimreader.core.api.saveOutcome
import kotlinx.coroutines.CancellationException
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
class ProgressStore @Inject constructor(
    private val context: Context,
    private val clients: ClientHolder,
    private val auth: AuthRepository,
    private val network: NetworkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), LocalProgress.serializer())
    private val lock = Mutex()
    private val syncLock = Mutex()
    private var cache: MutableMap<String, LocalProgress>? = null
    private val file get() = File(context.filesDir, "progress-store.json")

    /** Called once from the Application. */
    fun start() {
        scope.launch { auth.currentUser.filterNotNull().collect { retryPending() } }
        scope.launch { network.networkChanged.collect { if (auth.state.value is AppState.SignedIn) retryPending() } }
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
        if (auth.state.value !is AppState.SignedIn) return@withLock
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

    /** Sends one body; a transport failure counts as a retry, never as an answer. */
    private suspend fun push(bookId: Long, body: JsonObject): SaveOutcome = try {
        saveOutcome(clients.current().api.updateProgress(bookId, body).code()).also {
            if (it == SaveOutcome.REJECTED) Log.w(TAG, "Progress save for book $bookId refused by the server, not retried")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Progress save failed, kept pending", e)
        SaveOutcome.RETRY
    }

    /** Pushes every pending save; the ones the server could not answer stay pending. */
    suspend fun retryPending() {
        if (!clients.isConfigured || !network.isOnline.value) return
        if (!syncLock.tryLock()) return
        try {
            val pending = lock.withLock { entries().values.filter { it.pending } }
            for (p in pending) {
                if (push(p.bookId, p.body) != SaveOutcome.RETRY) settle(p.kind, p.bookId, p.body)
            }
        } finally {
            syncLock.unlock()
        }
    }

    fun retryPendingLater() {
        if (!network.isOnline.value) return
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
        if (!network.isOnline.value) return false
        var accepted = false
        val job = scope.launch {
            val outcome = push(bookId, body)
            if (outcome != SaveOutcome.RETRY) settle(kind, bookId, body)
            if (outcome == SaveOutcome.ACCEPTED) {
                accepted = true
                retryPendingLater()
            }
        }
        withTimeoutOrNull(SAVE_PUSH_WAIT_MS) { job.join() }
        return accepted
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
        val loaded = withContext(Dispatchers.IO) {
            runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyMap() }
                .getOrDefault(emptyMap())
        }
        return loaded.toMutableMap().also { cache = it }
    }

    private suspend fun persist() {
        val snapshot = cache?.toMap() ?: return
        withContext(Dispatchers.IO) {
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(json.encodeToString(serializer, snapshot))
            if (!temp.renameTo(file)) Log.w(TAG, "Could not replace the progress store")
        }
    }

    companion object {
        private const val TAG = "ProgressStore"
        private const val SAVE_PUSH_WAIT_MS = 1_500L
    }
}
