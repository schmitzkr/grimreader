package com.schmitzkr.grimreader.data

import android.os.SystemClock
import android.util.Log
import com.schmitzkr.grimreader.core.api.SaveOutcome
import com.schmitzkr.grimreader.core.api.saveOutcome
import com.schmitzkr.grimreader.core.sessions.ActiveSession
import com.schmitzkr.grimreader.core.sessions.ReadingSession
import com.schmitzkr.grimreader.core.sessions.finish
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Audio keeps counting in the background; a reader stops when it leaves the screen. */
enum class SessionKind { AUDIO, READER }

/**
 * Records stretches of reading and listening for the server's stats
 * pages. One session per kind runs at a time; a session the server could
 * not answer for is queued on the device and retried at launch, at sign-in
 * and after the next successful post. One it refuses outright (see
 * [saveOutcome]) is dropped, so a poison entry never re-posts on every launch.
 */
@Singleton
class SessionRepository @Inject constructor(
    private val clients: ClientHolder,
    private val settings: Settings,
    private val auth: AuthRepository,
    private val network: NetworkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = ConcurrentHashMap<SessionKind, ActiveSession>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val retryLock = Mutex()

    /** Called once from the Application. */
    fun start() {
        scope.launch { auth.currentUser.filterNotNull().collect { retryPending() } }
        scope.launch { network.networkChanged.collect { if (auth.state.value is AppState.SignedIn) retryPending() } }
    }

    fun begin(kind: SessionKind, bookId: Long, bookType: String, progress: Double, location: String?) {
        active[kind] = ActiveSession(
            bookId = bookId,
            bookType = bookType,
            startedAt = Instant.now(),
            startElapsedMs = SystemClock.elapsedRealtime(),
            startProgress = progress,
            startLocation = location,
        )
    }

    fun current(kind: SessionKind): ActiveSession? = active[kind]

    /** Ends the running session of [kind], if any; posts it when it was long enough to count. */
    fun end(kind: SessionKind, progress: Double, location: String?) {
        val a = active.remove(kind) ?: return
        val session = a.finish(Instant.now(), SystemClock.elapsedRealtime(), progress, location) ?: return
        // A reader closing after a sign-out: the post would fail and the
        // session would sit queued for the next account.
        if (auth.state.value !is AppState.SignedIn) return
        scope.launch {
            if (!network.isOnline.value) {
                enqueue(session)
                return@launch
            }
            when (post(session)) {
                SaveOutcome.ACCEPTED -> retryPending()
                SaveOutcome.RETRY -> enqueue(session)
                SaveOutcome.REJECTED -> Unit
            }
        }
    }

    /** Drops the running and the queued sessions; for a sign-out or server change. */
    suspend fun clear() {
        active.clear()
        retryLock.withLock { writePending(emptyList()) }
    }

    /** Posts one session; a transport failure counts as a retry, never as an answer. */
    private suspend fun post(session: ReadingSession): SaveOutcome = try {
        val body = json.encodeToJsonElement(ReadingSession.serializer(), session).jsonObject
        saveOutcome(clients.current().api.createReadingSession(body).code()).also {
            if (it == SaveOutcome.REJECTED) Log.w(TAG, "Session for book ${session.bookId} refused by the server, dropped")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Session post failed", e)
        SaveOutcome.RETRY
    }

    private suspend fun enqueue(session: ReadingSession) = retryLock.withLock {
        val pending = readPending() + session
        writePending(pending.takeLast(MAX_PENDING))
    }

    /** Posts every queued session in order; the ones the server could not answer for stay queued. */
    suspend fun retryPending() = retryLock.withLock {
        val pending = readPending()
        if (pending.isEmpty()) return@withLock
        if (!clients.isConfigured || !network.isOnline.value) return@withLock
        val stillPending = pending.filter { post(it) == SaveOutcome.RETRY }
        writePending(stillPending)
    }

    private suspend fun readPending(): List<ReadingSession> =
        settings.pendingSessions()?.let { raw ->
            runCatching { json.decodeFromString(ListSerializer(ReadingSession.serializer()), raw) }.getOrDefault(emptyList())
        } ?: emptyList()

    private suspend fun writePending(list: List<ReadingSession>) =
        settings.setPendingSessions(if (list.isEmpty()) null else json.encodeToString(ListSerializer(ReadingSession.serializer()), list))

    companion object {
        private const val TAG = "Sessions"
        private const val MAX_PENDING = 200
    }
}
