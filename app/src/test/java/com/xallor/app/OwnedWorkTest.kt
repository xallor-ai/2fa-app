package com.xallor.app

import com.xallor.app.lifecycle.launchOwned
import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class OwnedWorkTest {
    @Test fun `already cancelled and queued then cancelled scopes clean without starting a body`(): Unit = runBlocking {
        val parent = SupervisorJob().apply { cancel() }
        val input = "public fixture password".toCharArray()
        var calls = 0
        val body = AtomicInteger()
        val job = CoroutineScope(parent + Dispatchers.Unconfined).launchOwned({ calls++; input.fill('\u0000') }) { body.incrementAndGet() }
        job.join()
        assertEquals(0, body.get())
        assertEquals(1, calls)
        assertTrue(input.all { it == '\u0000' })

        val queued = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queued.addLast(block) }
        }
        val pendingParent = SupervisorJob()
        var released = 0
        val pending = CoroutineScope(pendingParent + dispatcher).launchOwned({ released++ }) { body.incrementAndGet() }
        pendingParent.cancel()
        while (queued.isNotEmpty()) queued.removeFirst().run()
        pending.join()
        assertEquals(0, body.get())
        assertEquals(1, released)
    }

    @Test fun `immediate completion failure and suspended cancellation release exactly once`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val errors = AtomicInteger()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> errors.incrementAndGet() })
        val released = AtomicInteger()
        scope.launchOwned({ released.incrementAndGet() }) {}.join()
        scope.launchOwned({ released.incrementAndGet() }) { error("Public fixture failure") }.join()
        val suspended = scope.launchOwned({ released.incrementAndGet() }) { awaitCancellation() }
        suspended.cancelAndJoin()
        assertEquals(3, released.get())
        assertEquals(1, errors.get())
        parent.cancel()
    }

    @Test fun `cancellation does not release material while a noncooperative worker still owns it`(): Unit = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val input = byteArrayOf(7)
            val cleaned = AtomicInteger()
            val parent = SupervisorJob()
            val job = CoroutineScope(parent + dispatcher).launchOwned({ input.fill(0); cleaned.incrementAndGet() }) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                assertEquals(7.toByte(), input.single())
            }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                parent.cancel()
                assertEquals(0, cleaned.get())
                release.countDown()
                job.join()
                assertEquals(1, cleaned.get())
                assertEquals(0.toByte(), input.single())
            } finally { release.countDown(); parent.cancel(); job.join() }
        }
    }
}
