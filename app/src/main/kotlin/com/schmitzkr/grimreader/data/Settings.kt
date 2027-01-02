package com.schmitzkr.grimreader.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.schmitzkr.grimreader.core.api.Session
import com.schmitzkr.grimreader.core.api.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.security.GeneralSecurityException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "grimreader")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Every persisted preference, as one typed surface over DataStore. */
@Singleton
class Settings internal constructor(private val context: Context, private val cipher: SessionCipher) {
    @Inject constructor(context: Context) : this(context, KeystoreCipher())

    private val store get() = context.dataStore

    val serverUrl: Flow<String?> = store.data.map { it[SERVER_URL] }
    val themeMode: Flow<ThemeMode> = store.data.map { p ->
        ThemeMode.entries.firstOrNull { it.name == p[THEME_MODE] } ?: ThemeMode.SYSTEM
    }
    val accent: Flow<String> = store.data.map { it[ACCENT] ?: "violet" }
    val oledBlack: Flow<Boolean> = store.data.map { it[OLED_BLACK] ?: false }
    val autoRewind: Flow<Boolean> = store.data.map { it[AUTO_REWIND] ?: true }
    val shakeToReset: Flow<Boolean> = store.data.map { it[SHAKE_TO_RESET] ?: true }
    val volumeKeyPaging: Flow<Boolean> = store.data.map { it[VOLUME_KEY_PAGING] ?: true }
    val volumeKeyReverse: Flow<Boolean> = store.data.map { it[VOLUME_KEY_REVERSE] ?: false }
    val keepScreenOn: Flow<Boolean> = store.data.map { it[KEEP_SCREEN_ON] ?: true }
    val homeUpNext: Flow<Boolean> = store.data.map { it[HOME_UP_NEXT] ?: true }
    val homeRecentlyFinished: Flow<Boolean> = store.data.map { it[HOME_RECENTLY_FINISHED] ?: true }
    val showDownloadsTab: Flow<Boolean> = store.data.map { it[SHOW_DOWNLOADS_TAB] ?: false }

    suspend fun serverUrlNow(): String? = store.data.first()[SERVER_URL]

    suspend fun setServerUrl(url: String?) = store.edit { p ->
        if (url == null) p.remove(SERVER_URL) else p[SERVER_URL] = url
    }

    suspend fun setThemeMode(mode: ThemeMode) = store.edit { it[THEME_MODE] = mode.name }
    suspend fun setAccent(name: String) = store.edit { it[ACCENT] = name }
    suspend fun setOledBlack(on: Boolean) = store.edit { it[OLED_BLACK] = on }
    suspend fun setAutoRewind(on: Boolean) = store.edit { it[AUTO_REWIND] = on }
    suspend fun setShakeToReset(on: Boolean) = store.edit { it[SHAKE_TO_RESET] = on }
    suspend fun setVolumeKeyPaging(on: Boolean) = store.edit { it[VOLUME_KEY_PAGING] = on }
    suspend fun setVolumeKeyReverse(on: Boolean) = store.edit { it[VOLUME_KEY_REVERSE] = on }
    suspend fun setKeepScreenOn(on: Boolean) = store.edit { it[KEEP_SCREEN_ON] = on }
    suspend fun setHomeUpNext(on: Boolean) = store.edit { it[HOME_UP_NEXT] = on }
    suspend fun setHomeRecentlyFinished(on: Boolean) = store.edit { it[HOME_RECENTLY_FINISHED] = on }
    suspend fun setShowDownloadsTab(on: Boolean) = store.edit { it[SHOW_DOWNLOADS_TAB] = on }

    // ── Library filters, remembered per library ───────────────────────────

    suspend fun libraryFilters(libraryId: Long): List<String>? =
        store.data.first()[stringPreferencesKey("library_filters_$libraryId")]?.split('|')

    suspend fun rememberLibraryFilters(libraryId: Long, sort: String, type: String, status: String) =
        store.edit { it[stringPreferencesKey("library_filters_$libraryId")] = "$sort|$type|$status" }

    // ── Reading sessions waiting to be posted ─────────────────────────────

    suspend fun pendingSessions(): String? = store.data.first()[PENDING_SESSIONS]
    suspend fun setPendingSessions(raw: String?) = store.edit { p ->
        if (raw == null) p.remove(PENDING_SESSIONS) else p[PENDING_SESSIONS] = raw
    }

    /** The /me id of the account whose progress, queued sessions and downloads are on this device. */
    suspend fun deviceOwnerId(): Long? = store.data.first()[DEVICE_OWNER_ID]
    suspend fun setDeviceOwnerId(id: Long?) = store.edit { p ->
        if (id == null) p.remove(DEVICE_OWNER_ID) else p[DEVICE_OWNER_ID] = id
    }

    suspend fun lastUpdateCheck(): Instant? = store.data.first()[LAST_UPDATE_CHECK]?.let { Instant.ofEpochMilli(it) }
    suspend fun setLastUpdateCheck(at: Instant) = store.edit { it[LAST_UPDATE_CHECK] = at.toEpochMilli() }

    val recentSearches: Flow<List<String>> = store.data.map { p ->
        p[RECENT_SEARCHES]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
    }

    suspend fun rememberSearch(query: String) = store.edit { p ->
        val current = p[RECENT_SEARCHES]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        p[RECENT_SEARCHES] = (listOf(query.trim()) + current.filter { !it.equals(query.trim(), ignoreCase = true) })
            .take(10).joinToString("\n")
    }

    suspend fun clearSearches() = store.edit { it.remove(RECENT_SEARCHES) }

    // ── Readers ───────────────────────────────────────────────────────────

    // Comic options (direction, webtoon mode, fit, margin trim, pages a screen, cover alone) per book or per series; see
    // ComicOptions. The server's comic settings carry none of them, so they live
    // on the device. A book's keys are comic_<option>_<bookId>, the same the
    // direction always used; a series' are comic_series_<option>_<series key>.
    private fun bookBool(name: String, bookId: Long) = booleanPreferencesKey("comic_${name}_$bookId")
    private fun seriesBool(name: String, series: String) = booleanPreferencesKey("comic_series_${name}_$series")
    private fun bookFit(bookId: Long) = stringPreferencesKey("comic_fit_$bookId")
    private fun seriesFit(series: String) = stringPreferencesKey("comic_series_fit_$series")
    private fun bookPages(bookId: Long) = stringPreferencesKey("comic_pages_$bookId")
    private fun seriesPages(series: String) = stringPreferencesKey("comic_series_pages_$series")
    private fun pagesOf(name: String?) = name?.let { n -> ComicPages.entries.firstOrNull { it.name == n } }

    private fun Preferences.bookLevel(bookId: Long) = ComicOptionLevel(
        rtl = this[bookBool("rtl", bookId)],
        webtoon = this[bookBool("webtoon", bookId)],
        fit = this[bookFit(bookId)]?.let { n -> ComicFit.entries.firstOrNull { it.name == n } },
        trim = this[bookBool("trim", bookId)],
        pages = pagesOf(this[bookPages(bookId)]),
        coverAlone = this[bookBool("cover", bookId)],
    )

    private fun Preferences.seriesLevel(series: String) = ComicOptionLevel(
        rtl = this[seriesBool("rtl", series)],
        webtoon = this[seriesBool("webtoon", series)],
        fit = this[seriesFit(series)]?.let { n -> ComicFit.entries.firstOrNull { it.name == n } },
        trim = this[seriesBool("trim", series)],
        pages = pagesOf(this[seriesPages(series)]),
        coverAlone = this[seriesBool("cover", series)],
    )

    private fun MutablePreferences.write(bookId: Long, series: String?, perSeries: Boolean, change: ComicOptionLevel) {
        val toSeries = perSeries && series != null
        change.rtl?.let { this[if (toSeries) seriesBool("rtl", series!!) else bookBool("rtl", bookId)] = it }
        change.webtoon?.let { this[if (toSeries) seriesBool("webtoon", series!!) else bookBool("webtoon", bookId)] = it }
        change.fit?.let { this[if (toSeries) seriesFit(series!!) else bookFit(bookId)] = it.name }
        change.trim?.let { this[if (toSeries) seriesBool("trim", series!!) else bookBool("trim", bookId)] = it }
        change.pages?.let { this[if (toSeries) seriesPages(series!!) else bookPages(bookId)] = it.name }
        change.coverAlone?.let { this[if (toSeries) seriesBool("cover", series!!) else bookBool("cover", bookId)] = it }
    }

    suspend fun comicOptions(bookId: Long, series: String?): ComicOptions {
        val p = store.data.first()
        return resolveComicOptions(p.bookLevel(bookId), series?.let { p.seriesLevel(it) })
    }

    /** Sets the options in [change] where this book's options are kept: its series, or the book alone. */
    suspend fun setComicOptions(bookId: Long, series: String?, perSeries: Boolean, change: ComicOptionLevel) =
        store.edit { it.write(bookId, series, perSeries, change) }

    /**
     * Moves where a book's options are kept, carrying the [current] values over so
     * nothing on screen changes: to the series (the book's own are dropped, so it
     * follows the series from now on), or to the book alone.
     */
    suspend fun keepComicOptions(bookId: Long, series: String, perSeries: Boolean, current: ComicOptions) = store.edit { p ->
        p.write(bookId, series, perSeries, ComicOptionLevel(
            rtl = current.rtl,
            webtoon = current.webtoon,
            fit = current.fit,
            trim = current.trim,
            pages = current.pages,
            coverAlone = current.coverAlone,
        ))
        if (perSeries) {
            p.remove(bookBool("rtl", bookId))
            p.remove(bookBool("webtoon", bookId))
            p.remove(bookFit(bookId))
            p.remove(bookBool("trim", bookId))
            p.remove(bookPages(bookId))
            p.remove(bookBool("cover", bookId))
        }
    }

    /** The EPUB reader's page theme (`light`, `sepia`, `dark`); null follows the app theme. */
    suspend fun epubTheme(): String? = store.data.first()[EPUB_THEME]
    suspend fun setEpubTheme(name: String) = store.edit { it[EPUB_THEME] = name }
    suspend fun epubFontPct(): Int = store.data.first()[EPUB_FONT_PCT] ?: 100
    suspend fun setEpubFontPct(pct: Int) = store.edit { it[EPUB_FONT_PCT] = pct }
    /** `book`, `serif` or `sans`. */
    suspend fun epubFont(): String = store.data.first()[EPUB_FONT] ?: "book"
    suspend fun setEpubFont(name: String) = store.edit { it[EPUB_FONT] = name }
    /** Line height as a percentage of the font size; 100 keeps the book's own. */
    suspend fun epubLinePct(): Int = store.data.first()[EPUB_LINE_PCT] ?: 100
    suspend fun setEpubLinePct(pct: Int) = store.edit { it[EPUB_LINE_PCT] = pct }

    /** One night-mode preference shared by the readers. */
    suspend fun readerNight(): Boolean = store.data.first()[READER_NIGHT] ?: false
    suspend fun setReaderNight(on: Boolean) = store.edit { it[READER_NIGHT] = on }

    suspend fun speedFor(bookId: Long): Float = store.data.first().let { p ->
        (p[doublePreferencesKey("speed_$bookId")] ?: p[DEFAULT_SPEED] ?: 1.0).toFloat()
    }

    suspend fun rememberSpeed(bookId: Long, speed: Float) = store.edit { p ->
        p[doublePreferencesKey("speed_$bookId")] = speed.toDouble()
        p[DEFAULT_SPEED] = speed.toDouble()
    }

    // ── OIDC in flight ────────────────────────────────────────────────────
    // Keyed by the server-issued state so a redirect that arrives in a fresh
    // process still finds its PKCE verifier and nonce. Cleared on use.

    suspend fun storeOidcPending(state: String, verifier: String, nonce: String) = store.edit { p ->
        val now = System.currentTimeMillis()
        // Sweep abandoned flows on every write; legacy unstamped entries have no age, so they go too.
        p.asMap().keys.filter { it.name.startsWith(OIDC_PENDING_PREFIX) }.forEach { k ->
            val stamp = (p[k] as? String)?.let(::pendingStamp)
            if (stamp == null || PendingExpiry.isStale(stamp, now)) p.remove(k)
        }
        p[stringPreferencesKey("$OIDC_PENDING_PREFIX$state")] = "$now\n$verifier\n$nonce"
    }

    suspend fun takeOidcPending(state: String): Pair<String, String>? {
        val key = stringPreferencesKey("$OIDC_PENDING_PREFIX$state")
        val raw = store.data.first()[key] ?: return null
        store.edit { it.remove(key) }
        val parts = raw.split('\n')
        val stamp = pendingStamp(raw)
        if (parts.size != 3 || stamp == null || PendingExpiry.isStale(stamp, System.currentTimeMillis())) return null
        return parts[1] to parts[2]
    }

    private fun pendingStamp(raw: String): Long? = raw.substringBefore('\n').toLongOrNull()

    // ── Session ───────────────────────────────────────────────────────────

    suspend fun readSession(): Session? {
        val p = store.data.first()
        val access = p[ACCESS_TOKEN] ?: return null
        val refresh = p[REFRESH_TOKEN] ?: return null
        val expiresAt = p[EXPIRES_AT]?.let { Instant.ofEpochMilli(it) }
        val session = try {
            Session(unwrap(access), unwrap(refresh), expiresAt)
        } catch (e: GeneralSecurityException) {
            // A lost or invalidated key: the tokens are unrecoverable, so the user signs in again.
            Log.w(TAG, "Could not unwrap the stored session; treating it as signed out", e)
            store.edit { it.remove(ACCESS_TOKEN); it.remove(REFRESH_TOKEN); it.remove(EXPIRES_AT) }
            return null
        }
        if (!WrappedFormat.isWrapped(access) || !WrappedFormat.isWrapped(refresh)) {
            // Legacy plaintext: re-save wrapped. Best effort; the session itself is still good.
            try {
                writeSession(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not migrate the stored session", e)
            }
        }
        return session
    }

    private fun unwrap(stored: String): String = if (WrappedFormat.isWrapped(stored)) cipher.decrypt(stored) else stored

    suspend fun writeSession(session: Session?) {
        // Wrap outside the edit lambda so a Keystore failure never leaves a half-written session.
        val wrapped = session?.let { cipher.encrypt(it.accessToken) to cipher.encrypt(it.refreshToken) }
        store.edit { p ->
            if (session == null || wrapped == null) {
                p.remove(ACCESS_TOKEN); p.remove(REFRESH_TOKEN); p.remove(EXPIRES_AT)
            } else {
                p[ACCESS_TOKEN] = wrapped.first
                p[REFRESH_TOKEN] = wrapped.second
                session.expiresAt?.let { p[EXPIRES_AT] = it.toEpochMilli() } ?: p.remove(EXPIRES_AT)
            }
        }
    }

    companion object {
        private const val TAG = "Settings"
        private const val OIDC_PENDING_PREFIX = "oidc_pending_"
        val SERVER_URL = stringPreferencesKey("server_url")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT = stringPreferencesKey("accent")
        val OLED_BLACK = booleanPreferencesKey("oled_black")
        val AUTO_REWIND = booleanPreferencesKey("auto_rewind")
        val DEFAULT_SPEED = doublePreferencesKey("speed_default")
        val ACCESS_TOKEN = stringPreferencesKey("access_token")
        val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        val EXPIRES_AT = longPreferencesKey("expires_at")
        val DEVICE_OWNER_ID = longPreferencesKey("device_owner_id")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check")
        val RECENT_SEARCHES = stringPreferencesKey("recent_searches")
        val READER_NIGHT = booleanPreferencesKey("reader_night")
        val EPUB_THEME = stringPreferencesKey("epub_theme")
        val EPUB_FONT_PCT = intPreferencesKey("epub_font_pct")
        val EPUB_FONT = stringPreferencesKey("epub_font")
        val EPUB_LINE_PCT = intPreferencesKey("epub_line_pct")
        val SHAKE_TO_RESET = booleanPreferencesKey("shake_to_reset")
        val VOLUME_KEY_PAGING = booleanPreferencesKey("volume_key_paging")
        val VOLUME_KEY_REVERSE = booleanPreferencesKey("volume_key_reverse")
        val SHOW_DOWNLOADS_TAB = booleanPreferencesKey("show_downloads_tab")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val HOME_UP_NEXT = booleanPreferencesKey("home_up_next")
        val HOME_RECENTLY_FINISHED = booleanPreferencesKey("home_recently_finished")
        val PENDING_SESSIONS = stringPreferencesKey("pending_sessions")
    }
}

/**
 * The in-memory session OkHttp reads on its own threads, persisted to
 * DataStore behind it. Loaded once at startup with [warm].
 *
 * Writes go through one queue with one consumer, so they reach disk in
 * the order [replace] was called: a token refresh and a sign-out moments
 * apart used to race as two independent coroutines, and the refresh
 * could land last and resurrect the account on the next cold start.
 */
@Singleton
class PersistedSessionStore @Inject constructor(private val settings: Settings) : SessionStore {
    @Volatile private var session: Session? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Write(val session: Session?, val done: CompletableDeferred<Unit>)

    private val writes = Channel<Write>(Channel.UNLIMITED)
    private val writeLock = Any()
    @Volatile private var lastWrite = CompletableDeferred(Unit)

    init {
        scope.launch {
            for (w in writes) {
                try {
                    settings.writeSession(w.session)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not persist the session", e)
                } finally {
                    w.done.complete(Unit)
                }
            }
        }
    }

    /** Blocks briefly on first launch; called before the first request. */
    fun warm() {
        session = runBlocking { settings.readSession() }
    }

    override fun current(): Session? = session

    /** Synchronous for OkHttp's threads; the memory update and the queue slot are taken together so disk order matches memory order. */
    override fun replace(session: Session?) {
        val write = Write(session, CompletableDeferred())
        synchronized(writeLock) {
            this.session = session
            lastWrite = write.done
            writes.trySend(write)
        }
    }

    /** Suspends until every [replace] so far is on disk. */
    suspend fun flush() = lastWrite.await()

    val isSignedIn: Boolean get() = session != null

    private companion object {
        const val TAG = "SessionStore"
    }
}
