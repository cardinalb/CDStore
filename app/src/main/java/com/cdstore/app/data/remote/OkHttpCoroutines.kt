// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/**
 * Cancellation-safe equivalent of Kotlin's [runCatching].
 *
 * Always rethrows [CancellationException] so structured coroutine cancellation
 * propagates cleanly instead of being swallowed into [Result.failure].
 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}

/**
 * Suspends until this OkHttp [Call] completes and returns its [Response],
 * automatically cancelling the underlying HTTP call if the coroutine is cancelled.
 *
 * Callers must close the returned [Response] (or prefer [executeCancellable] to
 * guarantee cleanup).
 */
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        // Abort the in-flight socket/call promptly; ignore errors if already finished
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resumeWith(Result.success(response))
            } else {
                // Close immediately if the coroutine cancelled as headers arrived to avoid leaking the connection
                response.close()
            }
        }
    })
}

/**
 * Executes this OkHttp [Call] with coroutine cancellation support and ensures the
 * [Response] is closed once [block] completes or throws.
 */
suspend inline fun <T> Call.executeCancellable(block: (Response) -> T): T {
    return awaitResponse().use(block)
}
