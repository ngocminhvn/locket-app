package com.locket.app.feature.caption

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException

/** Consume and close the response on OkHttp's dispatcher; cancellation also cancels the socket. */
internal suspend fun <T> Call.awaitCaptionResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching { response.use(read) })
            }
        })
    }

internal suspend fun <T> optionalCaptionLookup(block: suspend () -> T): T? =
    try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
