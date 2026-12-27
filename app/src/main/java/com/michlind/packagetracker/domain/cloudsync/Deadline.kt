package com.michlind.packagetracker.domain.cloudsync

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.io.IOException

/** A cloud call did not finish within its deadline. */
class CloudTimeoutException(timeoutMs: Long) : IOException("No answer within ${timeoutMs / 1000} s")

/**
 * Runs [block] with a deadline and turns running out of time into a
 * [CloudTimeoutException].
 *
 * A block that returns null has NOT timed out. Firebase's write, update and
 * delete tasks all complete with null, and an earlier version that used
 * withTimeoutOrNull read every successful write as a timeout.
 */
suspend fun <T> withDeadline(timeoutMs: Long, block: suspend () -> T): T =
    try {
        withTimeout(timeoutMs) { block() }
    } catch (e: TimeoutCancellationException) {
        throw CloudTimeoutException(timeoutMs)
    }
