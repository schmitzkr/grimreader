package com.schmitzkr.grimreader.ui

import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** `H:MM:SS`, or `MM:SS` under an hour. */
fun formatClock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** `1h 2m`, or `2m` under an hour. */
fun formatShort(ms: Long): String {
    val minutes = (ms / 60_000).coerceAtLeast(0)
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

/** `512 B`, `1.5 KB`, `312 MB`, `2.3 GB`. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.size - 1) { value /= 1024; unit++ }
    val text = if (value >= 100 || value == Math.floor(value)) "%.0f".format(value) else "%.1f".format(value)
    return "$text ${units[unit]}"
}

fun formatSpeed(speed: Float): String {
    val s = "%.2f".format(speed)
    return (if (s.endsWith("0")) "%.1f".format(speed) else s) + "×"
}

/** One line a person can act on, instead of a stack trace. */
fun friendlyError(error: Throwable): String = when (error) {
    is HttpException -> when (error.code()) {
        401 -> "The server did not accept your session. Check your connection or VPN, and sign in again if this continues."
        403 -> "You do not have permission to do that."
        404 -> "Not found on the server."
        429 -> "Too many requests. Try again in a moment."
        in 500..599 -> "The server had a problem (${error.code()})."
        else -> "Request failed (${error.code()})."
    }
    is UnknownHostException -> "Could not reach the server. Check the address and your connection."
    is SocketTimeoutException -> "The server took too long to answer."
    is IOException -> "Could not connect to the server."
    else -> error.message ?: "Something went wrong."
}

/**
 * [friendlyError] for the quick-send call. The server answers 404 with a
 * `{"status", "message"}` body both for a missing default email provider or
 * recipient and for things unrelated to settings (a deleted book, a server
 * without the endpoint), so only the first gets the settings advice.
 */
fun sendErrorMessage(error: Throwable): String {
    if (error is HttpException && error.code() == 404) {
        val body = runCatching { error.response()?.errorBody()?.string() }.getOrNull().orEmpty()
        if (body.contains("default email", ignoreCase = true)) {
            return "Set a default email provider and eReader address in Grimmory's email settings first."
        }
    }
    return friendlyError(error)
}
