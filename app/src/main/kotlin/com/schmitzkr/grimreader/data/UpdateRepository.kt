package com.schmitzkr.grimreader.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.schmitzkr.grimreader.BuildConfig
import com.schmitzkr.grimreader.core.api.withCancellableResponse
import com.schmitzkr.grimreader.core.update.isNewerVersion
import com.schmitzkr.grimreader.core.update.parseVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** The latest GitHub Release, whether or not it is newer than this build. */
data class Release(
    val version: String,
    val name: String,
    val notes: String,
    val apkUrl: String?,
    val pageUrl: String,
    val publishedAt: String?,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val fraction: Float? = null) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Checks GitHub Releases for a newer signed APK, downloads it into the app's
 * cache and hands it to the package installer. Unauthenticated: the repo is
 * public. Checked at most every six hours unless asked.
 */
@Singleton
class UpdateRepository @Inject constructor(
    private val context: Context,
    private val settings: Settings,
    private val network: NetworkMonitor,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .followSslRedirects(false)
        .build()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _latest = MutableStateFlow<Release?>(null)
    /** The latest release regardless of version, for the What's New sheet. */
    val latest: StateFlow<Release?> = _latest.asStateFlow()

    val installedVersion: String get() = BuildConfig.VERSION_NAME
    val installedCode: Int get() = BuildConfig.VERSION_CODE

    /** A dev build never has a release to compare with. */
    private val isDevBuild: Boolean get() = installedVersion.startsWith("0.0.0")

    suspend fun checkIfDue() {
        if (!network.isOnline.value) return
        val last = settings.lastUpdateCheck()
        if (last != null && Duration.between(last, Instant.now()) < Duration.ofHours(6)) return
        check()
    }

    suspend fun check() {
        val previous = startOperation(UpdateState.Checking) ?: return
        var result = previous
        try {
            val release = try {
                fetchLatest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                null
            }
            settings.setLastUpdateCheck(Instant.now())
            if (release == null) {
                result = UpdateState.Idle
                return
            }
            _latest.value = release
            val current = parseVersion(installedVersion)
            val latest = parseVersion(release.version)
            result = if (!isDevBuild && current != null && latest != null &&
                isNewerVersion(latest, current) && release.apkUrl != null
            ) UpdateState.Available(release) else UpdateState.Idle
        } finally {
            _state.value = result
        }
    }

    private fun startOperation(next: UpdateState): UpdateState? {
        val previous = _state.value
        if (previous == UpdateState.Checking || previous is UpdateState.Downloading) return null
        return if (_state.compareAndSet(previous, next)) previous else null
    }

    /** Clears a failure message. An available update is never dismissed here: it stays until installed. */
    fun dismiss() {
        val state = _state.value
        if (state is UpdateState.Failed) _state.compareAndSet(state, UpdateState.Idle)
    }

    /** Downloads the APK and opens the installer; the user finishes there. */
    suspend fun install(release: Release) {
        val url = release.apkUrl ?: return
        if (startOperation(UpdateState.Downloading(release)) == null) return
        val dir = File(context.cacheDir, "updates")
        val file = File(dir, "grimreader-${release.version}.apk")
        try {
            http.newCall(Request.Builder().url(url).build()).withCancellableResponse { response ->
                if (!response.isSuccessful) error("Download failed (${response.code})")
                dir.mkdirs()
                val body = response.body
                val total = body.contentLength()
                if (total > 0) _state.value = UpdateState.Downloading(release, 0f)
                var read = 0L
                body.byteStream().use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            read += n
                            if (total > 0) {
                                _state.value = UpdateState.Downloading(
                                    release,
                                    (read.toFloat() / total).coerceIn(0f, 1f),
                                )
                            }
                        }
                    }
                }
            }
            verifyApk(file)?.let { problem ->
                file.delete()
                Log.w(TAG, "Rejected downloaded update: $problem")
                _state.value = UpdateState.Failed(problem)
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            _state.value = UpdateState.Available(release)
        } catch (e: CancellationException) {
            file.delete()
            _state.value = UpdateState.Available(release)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Update install failed", e)
            _state.value = UpdateState.Failed(e.message ?: "Update failed")
        }
    }

    /**
     * Checks the downloaded archive before the installer sees it: same package,
     * strictly higher version code, and the same signing certificates as the
     * running app. Returns a user-facing problem, or null when it is fine.
     * Below API 28 the legacy `GET_SIGNATURES` flag is used instead of
     * `GET_SIGNING_CERTIFICATES`.
     */
    @Suppress("DEPRECATION")
    private fun verifyApk(file: File): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(file.path, flags)
            ?: return "The downloaded update is not a valid app package"
        val installed = try {
            pm.getPackageInfo(context.packageName, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            return "Could not read the installed app's signature"
        }
        if (archive.packageName != context.packageName) {
            return "The downloaded update is for a different app"
        }
        if (versionCodeOf(archive) <= versionCodeOf(installed)) {
            return "The downloaded update is not newer than the installed version"
        }
        val archiveSigners = signersOf(archive)
        if (archiveSigners.isEmpty() || archiveSigners != signersOf(installed)) {
            return "The downloaded update is not signed with this app's key"
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signersOf(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        return sigs.orEmpty().map { it.toCharsString() }.toSet()
    }

    private suspend fun fetchLatest(): Release {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "GrimReader/$installedVersion")
            .build()
        return http.newCall(request).withCancellableResponse { response ->
            if (!response.isSuccessful) error("GitHub answered ${response.code}")
            val body = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
            body.toRelease()
        }
    }

    private fun JsonObject.toRelease(): Release {
        fun str(key: String) = this[key]?.jsonPrimitive?.content
        val apk = this["assets"]?.jsonArray
            ?.map { it.jsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.content == "grimreader.apk" }
        return Release(
            version = str("tag_name").orEmpty().removePrefix("v"),
            name = str("name").orEmpty(),
            notes = str("body").orEmpty(),
            apkUrl = apk?.get("browser_download_url")?.jsonPrimitive?.content,
            pageUrl = str("html_url") ?: "https://github.com/$REPO/releases",
            publishedAt = str("published_at"),
        )
    }

    companion object {
        private const val TAG = "UpdateRepository"
        const val REPO = "schmitzkr/grimreader"
    }
}
