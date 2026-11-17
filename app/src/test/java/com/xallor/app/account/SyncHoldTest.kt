package com.xallor.app.account

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SyncHoldTest {
    @Test fun `release is idempotent and only releases its own operation`() {
        val holds = SyncHold()
        val old = holds.acquire()
        assertTrue(holds.held)
        val current = holds.acquire()
        assertFalse(old.release())
        assertTrue(holds.held)
        assertTrue(current.release())
        assertFalse(current.release())
        assertFalse(holds.held)
    }

    @Test fun `invalidation detaches old generation before another operation starts`() {
        val holds = SyncHold()
        val old = holds.acquire()
        holds.clear()
        assertFalse(holds.held)
        val current = holds.acquire()
        assertFalse(old.release())
        assertTrue(holds.held)
        assertTrue(current.release())
    }

    @Test fun `concurrent completion callbacks release a token exactly once`() {
        val holds = SyncHold()
        val token = holds.acquire()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val releases = (1..20).map { pool.submit<Boolean> { token.release() } }
            assertEquals(1, releases.count { it.get(5, TimeUnit.SECONDS) })
            assertFalse(holds.held)
        } finally { pool.shutdownNow() }
    }
}
