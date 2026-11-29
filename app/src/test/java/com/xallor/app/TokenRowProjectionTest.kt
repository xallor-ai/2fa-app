package com.xallor.app

import com.xallor.model.*
import com.xallor.otp.Totp
import com.xallor.vault.VaultDocument
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class TokenRowProjectionTest {
    private fun document(seed: Byte = 1, count: Int = 1) = VaultDocument((1..count).map { n ->
        TokenEntry("GitHub", "public-$n", SecretBytes(ByteArray(20) { seed }), id = UUID(0, n.toLong()).toString())
    })
    private fun CountDownLatch.awaitChecked() = check(await(5, TimeUnit.SECONDS)) { "Worker did not reach barrier" }

    @Test fun realOtpRunsOffOwnerThreadAndCountdownReusesSameWindow() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val owner = Thread.currentThread()
            val clock = AtomicLong(58)
            val calls = AtomicInteger()
            val renderer = TokenRowProjection(worker, clock::get) {
                TokenRowCache { token, time ->
                    assertNotSame(owner, Thread.currentThread()); calls.incrementAndGet()
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            document().use { doc ->
                val first = renderer.render(doc)!!.single()
                assertEquals(Totp.generate(doc.entries.single().secret, OtpParameters(), 58), first.code)
                assertEquals(2, first.remaining)
                clock.set(59)
                assertEquals(first.copy(remaining = 1), renderer.render(doc)!!.single())
                assertEquals(1, calls.get())
                clock.set(60)
                assertEquals(30, renderer.render(doc)!!.single().remaining)
                assertEquals(2, calls.get())
                renderer.clear()
            }
        }
    }

    @Test fun invalidatingDuringCalculationRejectsBatchAndAllowsImmediateSecretClose() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val started = CountDownLatch(1); val release = CountDownLatch(1)
            val renderer = TokenRowProjection(worker, { 59 }) {
                TokenRowCache { token, time ->
                    started.countDown(); release.awaitChecked()
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            val doc = document(count = 20)
            val pending = async(start = CoroutineStart.UNDISPATCHED) { renderer.render(doc) }
            try {
                started.awaitChecked()
                renderer.clear(); doc.close()
                assertThrows(IllegalStateException::class.java) { doc.entries.first().secret.useBytes { it.size } }
            } finally { release.countDown() }
            assertNull(pending.await())
        }
    }

    @Test fun replacingSameIdWhileWorkerRunsPublishesOnlyNewSeedAndMetadata() = runBlocking {
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { worker ->
            val started = CountDownLatch(1); val release = CountDownLatch(1)
            val calls = AtomicInteger()
            val renderer = TokenRowProjection(worker, { 59 }) {
                TokenRowCache { token, time ->
                    if (calls.incrementAndGet() == 1) { started.countDown(); release.awaitChecked() }
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            document(1).use { old -> document(9).use { fresh ->
                val pending = async(start = CoroutineStart.UNDISPATCHED) { renderer.render(old) }
                try {
                    started.awaitChecked()
                    val replacement = renderer.render(fresh)!!.single()
                    assertEquals(Totp.generate(fresh.entries.single().secret, OtpParameters(), 59), replacement.code)
                    old.close()
                } finally { release.countDown() }
                assertNull(pending.await())
                assertEquals(Totp.generate(fresh.entries.single().secret, OtpParameters(), 59), renderer.render(fresh)!!.single().code)
                renderer.clear()
            } }
        }
    }

    @Test fun invalidationAlsoRejectsCompletedResultQueuedForOwnerThread() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        executor.asCoroutineDispatcher().use { worker ->
            val calculationFinished = CountDownLatch(1)
            val renderer = TokenRowProjection(worker, { 59 }) {
                TokenRowCache { token, time ->
                    Totp.generate(token.secret, token.parameters, time).also { calculationFinished.countDown() }
                }
            }
            document().use { doc ->
                val pending = async(start = CoroutineStart.UNDISPATCHED) { renderer.render(doc) }
                calculationFinished.awaitChecked()
                // Drain the worker so withContext has fully released and the
                // completion is queued on this blocked owner thread (cannot run yet).
                val drained = CountDownLatch(1)
                executor.execute { drained.countDown() }
                drained.awaitChecked()
                renderer.clear(); doc.close()
                assertNull(pending.await())
            }
        }
    }

    @Test fun clockCrossingForwardOrBackBeforePublicationRecalculatesCorrectCounter() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            for ((before, after) in listOf(59L to 60L, 60L to 59L, 59L to 20_000_000_000L)) {
                val clock = AtomicLong(before); val calls = AtomicInteger()
                val renderer = TokenRowProjection(worker, clock::get) {
                    TokenRowCache { token, time ->
                        val code = Totp.generate(token.secret, token.parameters, time)
                        if (calls.incrementAndGet() == 1) clock.set(after)
                        code
                    }
                }
                document().use { doc ->
                    val result = renderer.render(doc)!!.single()
                    assertEquals(Totp.generate(doc.entries.single().secret, OtpParameters(), after), result.code)
                    assertEquals(Totp.remainingSeconds(30, after), result.remaining)
                    assertEquals(2, calls.get()); renderer.clear()
                }
            }
        }
    }

    @Test fun sameCounterClockChangeUpdatesCountdownWithoutAnotherHmac() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val clock = AtomicLong(58); val calls = AtomicInteger()
            val renderer = TokenRowProjection(worker, clock::get) {
                TokenRowCache { token, time ->
                    calls.incrementAndGet(); clock.set(59)
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            document().use { doc ->
                assertEquals(1, renderer.render(doc)!!.single().remaining)
                assertEquals(1, calls.get()); renderer.clear()
            }
        }
    }

    @Test fun cancellationDuringBatchDoesNotCommitPartialCache() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val started = CountDownLatch(1); val release = CountDownLatch(1); val calls = AtomicInteger()
            val renderer = TokenRowProjection(worker, { 59 }) {
                TokenRowCache { token, time ->
                    if (calls.incrementAndGet() == 1) { started.countDown(); release.awaitChecked() }
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            document(count = 2).use { doc ->
                val pending = async(start = CoroutineStart.UNDISPATCHED) { renderer.render(doc) }
                try { started.awaitChecked(); pending.cancel() } finally { release.countDown() }
                pending.join()
                assertTrue(pending.isCancelled)
                assertEquals(2, renderer.render(doc)!!.size)
                assertEquals(3, calls.get()); renderer.clear()
            }
        }
    }

    @Test fun wholeBatchFailureDoesNotRetainPartialRowsOrPoisonNextRender() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val calls = AtomicInteger()
            val renderer = TokenRowProjection(worker, { 59 }) {
                TokenRowCache { token, time ->
                    if (calls.incrementAndGet() == 2) error("Controlled computation failure")
                    Totp.generate(token.secret, token.parameters, time)
                }
            }
            document(count = 2).use { doc ->
                var rejected = false
                try { renderer.render(doc) } catch (_: IllegalStateException) { rejected = true }
                assertTrue(rejected)
                val rows = renderer.render(doc)!!
                assertEquals(2, rows.size); assertEquals(4, calls.get())
                doc.entries.zip(rows).forEach { (token, row) -> assertEquals(Totp.generate(token.secret, token.parameters, 59), row.code) }
                renderer.clear()
            }
        }
    }

    @Test fun removalAndEmptySnapshotDoNotResurrectCachedEntries() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            val renderer = TokenRowProjection(worker, { 59 })
            document(count = 2).use { original ->
                assertEquals(2, renderer.render(original)!!.size)
                original.copyOwned(entries = original.entries.drop(1)).use { removed ->
                    assertEquals(listOf(original.entries.last().id), renderer.render(removed)!!.map { it.id })
                }
                VaultDocument().use { assertTrue(renderer.render(it)!!.isEmpty()) }
                renderer.clear()
            }
        }
    }
}
