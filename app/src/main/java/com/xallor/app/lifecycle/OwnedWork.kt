package com.xallor.app.lifecycle

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Cleanup only releases thread-safe owned resources; UI completion belongs inside block. */
internal fun CoroutineScope.launchOwned(cleanup: () -> Unit, block: suspend CoroutineScope.() -> Unit): Job {
    val released = AtomicBoolean(false)
    fun release() { if (released.compareAndSet(false, true)) cleanup() }
    return try {
        launch {
            try { block() } finally { release() }
        }.also { job ->
            // A cancelled scope or queued coroutine may never enter the body/finally.
            job.invokeOnCompletion { release() }
        }
    } catch (failure: Throwable) {
        release()
        throw failure
    }
}
