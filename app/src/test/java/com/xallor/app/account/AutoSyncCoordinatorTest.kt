package com.xallor.app.account

import com.xallor.sync.SyncRunResult
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AutoSyncCoordinatorTest {
    @Test fun `a terminal failure still advances retry history before an explicit wake`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val pauses = Pauses()
        var failures = 0
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork { throw IOException("Public fixture failure") } },
            { ++failures > 1 }, pause = pauses::wait)
        try {
            loop.request()
            assertEquals(1, failures)
            assertTrue(pauses.pending.isEmpty())
            loop.request()
            assertEquals(20_000L, pauses.pending.removeFirst().millis)
        } finally { loop.stop(); parent.cancelAndJoin() }
    }
    @Test fun `requests reentering start change or publish coalesce without reversing publication`(): Unit = runBlocking {
        for (entry in listOf("start", "change", "publish")) {
            val parent = SupervisorJob()
            val scope = CoroutineScope(parent + Dispatchers.Unconfined)
            val published = mutableListOf<SyncRunResult?>()
            var runs = 0
            var captures = 0
            var requested = false
            lateinit var loop: AutoSyncCoordinator
            fun reenter(at: String) {
                if (entry == at && !requested) {
                    requested = true
                    loop.request()
                    assertEquals(1, captures, "No new capture during $at callback")
                }
            }
            loop = AutoSyncCoordinator(scope, { true }, { captures++; AutoSyncWork {
                AutoSyncUpdate(if (++runs == 1) SyncRunResult.UP_TO_DATE else SyncRunResult.DISABLED, changed = true)
            } }, {
                published += it.result
                reenter("publish")
                it.result != SyncRunResult.DISABLED
            }, starting = { reenter("start") }, changed = { reenter("change") })
            try {
                loop.request()
                assertEquals(2, runs, entry)
                assertEquals(listOf(SyncRunResult.UP_TO_DATE, SyncRunResult.DISABLED), published, entry)
            } finally { loop.stop(); parent.cancelAndJoin() }
        }
    }
    private class Pauses {
        data class Pending(val millis: Long, val release: CompletableDeferred<Unit> = CompletableDeferred())
        val pending = ArrayDeque<Pending>()
        suspend fun wait(millis: Long) {
            if (millis == 0L) return
            val next = Pending(millis)
            pending.addLast(next)
            next.release.await()
        }
    }

    @Test fun `ineligible cancelled and unavailable sessions never allocate a worker`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        var eligible = false
        var captures = 0
        var starts = 0
        val loop = AutoSyncCoordinator(scope, { eligible }, { captures++; null }, { error("No result expected") },
            starting = { starts++ })
        loop.request()
        assertEquals(0, captures)
        eligible = true
        loop.request()
        assertEquals(1, captures)
        assertEquals(0, starts)
        parent.cancelAndJoin()
        loop.request()
        assertEquals(1, captures)
    }

    @Test fun `immediately finished work cannot overwrite the scheduled followup job`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val pauses = Pauses()
        var runs = 0
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork {
            runs++
            AutoSyncUpdate(if (runs == 1) SyncRunResult.PROGRESS else SyncRunResult.DISABLED)
        } }, { it.result != SyncRunResult.DISABLED }, pause = pauses::wait)
        try {
            loop.request()
            val sleeping = pauses.pending.removeFirst()
            assertEquals(1_000L, sleeping.millis)
            loop.request()
            assertEquals(2, runs)
            sleeping.release.complete(Unit)
            assertEquals(2, runs)
            assertTrue(pauses.pending.isEmpty())
        } finally { loop.stop(); parent.cancelAndJoin() }
    }

    @Test fun `multiple wakes during a cycle coalesce to one immediate followup`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val release = CompletableDeferred<Unit>()
        var runs = 0
        val pauses = Pauses()
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork {
            if (++runs == 1) release.await()
            AutoSyncUpdate(if (runs == 1) SyncRunResult.UP_TO_DATE else SyncRunResult.DISABLED)
        } }, { it.result != SyncRunResult.DISABLED }, pause = pauses::wait)
        try {
            loop.request()
            repeat(4) { loop.request() }
            assertEquals(1, runs)
            release.complete(Unit)
            assertEquals(2, runs)
            assertTrue(pauses.pending.isEmpty())
        } finally { release.complete(Unit); loop.stop(); parent.cancelAndJoin() }
    }

    @Test fun `late cancelled completion cannot publish or clear a newer running task`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val old = CompletableDeferred<Unit>()
        val fresh = CompletableDeferred<Unit>()
        val stopped = mutableListOf<Boolean>()
        val published = mutableListOf<SyncRunResult?>()
        var runs = 0
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork {
            when (++runs) {
                1 -> withContext(NonCancellable) { old.await() }
                2 -> fresh.await()
                else -> error("Running task was lost")
            }
            AutoSyncUpdate(SyncRunResult.DISABLED)
        } }, { published += it.result; false }, stopped = { stopped += it })
        try {
            loop.request()
            loop.stop()
            loop.request()
            old.complete(Unit)
            repeat(3) { loop.request() }
            assertEquals(2, runs)
            assertTrue(published.isEmpty())
            fresh.complete(Unit)
            assertEquals(listOf(SyncRunResult.DISABLED), published)
            assertEquals(listOf(true), stopped)
        } finally { old.complete(Unit); fresh.complete(Unit); loop.stop(); parent.cancelAndJoin() }
    }

    @Test fun `cycle failure advances retry and a successful cycle resets it`(): Unit = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        val pauses = Pauses()
        var runs = 0
        val failures = mutableListOf<Boolean>()
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork {
            if (++runs != 2) throw IOException("Public fixture offline")
            AutoSyncUpdate(SyncRunResult.UP_TO_DATE)
        } }, { failures += (it.failure != null); true }, pause = pauses::wait)
        try {
            loop.request()
            val failureWait = pauses.pending.removeFirst()
            assertEquals(10_000L, failureWait.millis)
            failureWait.release.complete(Unit)
            val successWait = pauses.pending.removeFirst()
            assertEquals(30_000L, successWait.millis)
            successWait.release.complete(Unit)
            assertEquals(10_000L, pauses.pending.removeFirst().millis)
            assertEquals(listOf(true, false, true), failures)
        } finally { loop.stop(); parent.cancelAndJoin() }
    }

    @Test fun `publication local notification and start stay on the owner dispatcher`(): Unit = runBlocking {
        val owner = Thread.currentThread()
        val parent = SupervisorJob(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + parent)
        val published = CompletableDeferred<Unit>()
        val notifications = AtomicInteger()
        val loop = AutoSyncCoordinator(scope, { true }, { AutoSyncWork {
            withContext(Dispatchers.Default) {
                assertNotSame(owner, Thread.currentThread())
                AutoSyncUpdate(SyncRunResult.DISABLED, changed = true)
            }
        } }, { assertSame(owner, Thread.currentThread()); published.complete(Unit); false },
            starting = { assertSame(owner, Thread.currentThread()) },
            changed = { assertSame(owner, Thread.currentThread()); notifications.incrementAndGet() })
        try {
            loop.request()
            withTimeout(5_000) { published.await() }
            assertEquals(1, notifications.get())
        } finally { loop.stop(); parent.cancelAndJoin() }
    }
}
