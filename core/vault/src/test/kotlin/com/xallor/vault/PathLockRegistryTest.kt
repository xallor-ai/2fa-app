package com.xallor.vault

import java.nio.file.Paths
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class PathLockRegistryTest {
    // Retention is the regression under test. Keep diagnostics in the test, rather than
    // adding a production API that exposes mutable lock/lease internals.
    private fun retainedPaths(registry: PathLockRegistry): Int {
        val field = PathLockRegistry::class.java.getDeclaredField("entries").apply { isAccessible = true }
        val entries = field.get(registry) as Map<*, *>
        return synchronized(entries) { entries.size }
    }

    @Test fun `completed paths and callback failures release all registry entries`() {
        val registry = PathLockRegistry()
        repeat(16_384) { index ->
            registry.withLock(Paths.get("journals", "$index.bin")) { assertEquals(1, retainedPaths(registry)) }
        }
        assertEquals(0, retainedPaths(registry))
        assertFailsWith<AssertionError> {
            registry.withLock(Paths.get("failed.bin")) { throw AssertionError("Public fixture failure") }
        }
        assertEquals(0, retainedPaths(registry))
        registry.withLock(Paths.get("failed.bin")) { assertEquals(1, retainedPaths(registry)) }
        assertEquals(0, retainedPaths(registry))
    }

    @Test fun `normalized reentrant paths share one entry until the outer operation leaves`() {
        val registry = PathLockRegistry()
        val path = Paths.get("journals", "stable.bin")
        registry.withLock(path) {
            registry.withLock(Paths.get("journals", "child", "..", "stable.bin").toAbsolutePath()) {
                assertEquals(1, retainedPaths(registry))
            }
            assertEquals(1, retainedPaths(registry))
        }
        assertEquals(0, retainedPaths(registry))
    }

    @Test fun `owners waiters and newcomers stay exclusive as entries retire`() {
        val registry = PathLockRegistry()
        val path = Paths.get("journals", "stable.bin")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val total = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val owner = pool.submit {
                registry.withLock(path) {
                    active.incrementAndGet()
                    entered.countDown()
                    try { check(release.await(10, TimeUnit.SECONDS)) }
                    finally { active.decrementAndGet() }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val contenders = (0..2).map { index -> pool.submit {
                val normalized = if (index == 0) path.toAbsolutePath() else Paths.get("journals", "child", "..", "stable.bin")
                repeat(2000) {
                    registry.withLock(normalized) {
                        val running = active.incrementAndGet()
                        try {
                            maximum.updateAndGet { maxOf(it, running) }
                            total.incrementAndGet()
                            Thread.yield()
                        } finally { active.decrementAndGet() }
                    }
                }
            } }
            release.countDown()
            owner.get(10, TimeUnit.SECONDS)
            contenders.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, maximum.get())
            assertEquals(6000, total.get())
            assertEquals(0, retainedPaths(registry))
        } finally {
            release.countDown()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
