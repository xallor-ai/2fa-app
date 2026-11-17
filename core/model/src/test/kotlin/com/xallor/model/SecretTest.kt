package com.xallor.model

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class SecretTest {
    @Test fun `close rejects new borrows without waiting for an existing callback and clears its copy on failure`() {
        val secret = SecretBytes(ByteArray(20) { 42 })
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        var borrowed: ByteArray? = null
        try {
            val callback = executor.submit<Unit> {
                secret.useBytes { bytes ->
                    borrowed = bytes
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    // close owns the original, while the callback still owns its temporary copy.
                    assertTrue(bytes.all { it == 42.toByte() })
                    error("callback failure")
                }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            executor.submit { secret.close() }.get(1, TimeUnit.SECONDS)
            assertFailsWith<IllegalStateException> { secret.useBytes { fail("Closed secret was borrowed") } }
            assertTrue(borrowed!!.all { it == 42.toByte() })
            release.countDown()
            val failure = assertFailsWith<ExecutionException> { callback.get(10, TimeUnit.SECONDS) }
            assertTrue(failure.cause is IllegalStateException)
            assertEquals("callback failure", failure.cause!!.message)
            assertTrue(borrowed!!.all { it == 0.toByte() })
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
            secret.close()
        }
    }

    @Test fun `independent borrowers can enter callbacks concurrently and receive isolated copies`() {
        SecretBytes(ByteArray(20) { 42 }).use { secret ->
            val entered = CountDownLatch(2)
            val release = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val callbacks = (1..2).map { value ->
                    executor.submit<ByteArray> {
                        secret.useBytes { bytes ->
                            bytes.fill(value.toByte())
                            entered.countDown()
                            check(release.await(10, TimeUnit.SECONDS))
                            assertTrue(bytes.all { it == value.toByte() })
                            bytes
                        }
                    }
                }
                assertTrue(entered.await(2, TimeUnit.SECONDS), "Callbacks must not hold the secret monitor")
                release.countDown()
                callbacks.forEach { assertTrue(it.get(10, TimeUnit.SECONDS).all { byte -> byte == 0.toByte() }) }
                secret.useBytes { assertTrue(it.all { byte -> byte == 42.toByte() }) }
            } finally {
                release.countDown()
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun `ownership is copied and temporary buffers cleared even on failure`() {
        val input = ByteArray(20) { 42 }
        val secret = SecretBytes(input)
        input.fill(1)
        var retained: ByteArray? = null
        assertFailsWith<IllegalStateException> {
            secret.useBytes { retained = it; assertEquals(42.toByte(), it[0]); error("test failure") }
        }
        assertTrue(retained!!.all { it == 0.toByte() })
        secret.useBytes { assertEquals(42.toByte(), it[0]); it.fill(2) }
        secret.useBytes { assertEquals(42.toByte(), it[0]) }
        secret.close()
        secret.close()
        assertFailsWith<IllegalStateException> { secret.useBytes { it.size } }
        assertEquals("SecretBytes([REDACTED])", secret.toString())
    }

    @Test fun `labels are arbitrary account names and diagnostics redacted`() {
        TokenEntry("GitHub", "a-user", SecretBytes(ByteArray(20)), accountAlias = "my-work").use {
            assertEquals("my-work", it.displayAccount)
            assertEquals("a-user", it.accountLabel)
            assertEquals("TokenEntry([REDACTED])", it.toString())
        }
        assertFalse(validLabel("bad\nname"))
        assertFalse(validLabel(" "))
        assertFalse(validLabel("x".repeat(257)))
    }
}

