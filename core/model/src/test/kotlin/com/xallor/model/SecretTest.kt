package com.xallor.model

import kotlin.test.*

class SecretTest {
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

