package com.schmitzkr.grimreader.core.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Response

/** Runs the call off the main thread and cancels it even during a blocked body read. */
suspend fun <T> Call.withCancellableResponse(block: suspend (Response) -> T): T = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            this@withCancellableResponse.cancel()
        }
    }
    try {
        withContext(Dispatchers.IO) { execute().use { block(it) } }
    } catch (e: Exception) {
        // OkHttp may report a cancelled socket as an IOException.
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        watcher.cancel()
    }
}
