package com.xallor.app

import com.xallor.vault.VaultDocument
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owner-thread API, CPU-dispatcher calculations. Documents remain owned by the
 * ViewModel: clear BEFORE closing/replacing one. No extra secret copies are kept.
 * SecretBytes serializes its individual use/close; invalidation stops the next
 * row and rejects the entire old result, including already queued completions.
 */
internal class TokenRowProjection(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val epochSeconds: () -> Long = { System.currentTimeMillis().coerceAtLeast(0) / 1000 },
    private val cacheFactory: () -> TokenRowCache = { TokenRowCache() },
) {
    private class Session(val document: VaultDocument, val cache: TokenRowCache) {
        val valid = AtomicBoolean(true)
        val mutex = Mutex()
    }
    private class Invalidated : RuntimeException()
    private var session: Session? = null

    fun clear() {
        val old = session ?: return
        session = null
        old.valid.set(false)
        // Never block the owner thread behind a batch. An active worker clears
        // its own cache in finally before releasing the mutex.
        if (old.mutex.tryLock()) {
            try { old.cache.clear() } finally { old.mutex.unlock() }
        }
    }

    suspend fun render(document: VaultDocument): List<TokenRow>? {
        if (session?.document !== document) {
            clear()
            session = Session(document, cacheFactory())
        }
        val active = checkNotNull(session)
        try {
            while (session === active) {
                val (computedAt, rows) = withContext(dispatcher) {
                    active.mutex.withLock {
                        val context = currentCoroutineContext()
                        fun checkpoint() {
                            context.ensureActive()
                            if (!active.valid.get()) throw Invalidated()
                        }
                        try {
                            checkpoint()
                            val time = epochSeconds()
                            time to active.cache.render(document, time, ::checkpoint)
                        } catch (failure: Throwable) {
                            active.cache.clear()
                            throw failure
                        } finally {
                            if (!active.valid.get()) active.cache.clear()
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (session !== active) return null
                val now = epochSeconds()
                require(now >= 0) { "Invalid time" }
                // A dispatcher delay or clock adjustment can cross any token's
                // counter. Recompute before publishing, also on backwards jumps.
                if (rows.any { computedAt / it.period != now / it.period }) continue
                return rows.map { row ->
                    val remaining = row.period - (now % row.period).toInt()
                    if (row.remaining == remaining) row else row.copy(remaining = remaining)
                }
            }
            return null
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (session !== active || failure is Invalidated) return null
            clear()
            throw failure
        }
    }
}
