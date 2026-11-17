package com.xallor.app.account

import com.xallor.sync.SyncRunResult

/** Pure scheduling policy. It owns no coroutine, account key, transport or storage. */
internal class AutoSyncScheduler {
    private var retryMillis = INITIAL_RETRY
    private var wakeRequested = false

    fun requestImmediate() { wakeRequested = true }
    fun consumeWake(): Boolean = wakeRequested.also { wakeRequested = false }
    fun resetRetry() { retryMillis = INITIAL_RETRY }
    fun failureDelay(): Long {
        retryMillis = (retryMillis * 2).coerceAtMost(MAX_RETRY)
        return retryMillis
    }
    fun nextDelay(result: SyncRunResult?, failed: Boolean, immediateWake: Boolean): Long {
        // A wake changes when to run, not whether the failed attempt happened.
        val failureDelay = if (failed) failureDelay() else null
        return when {
            immediateWake -> 0L
            failureDelay != null -> failureDelay
            result in setOf(SyncRunResult.PROGRESS, SyncRunResult.RETRY, SyncRunResult.WAITING_UNDO) -> 1_000L
            else -> 30_000L
        }
    }

    companion object { const val INITIAL_RETRY = 5_000L; const val MAX_RETRY = 300_000L }
}
