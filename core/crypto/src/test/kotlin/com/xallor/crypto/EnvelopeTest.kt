package com.xallor.crypto

import kotlin.test.*

class EnvelopeTest {
    private val context = "xallor:test:vault:1"

    @Test fun `raw key round trip nonces differ and plaintext absent`() {
        val data = "private-test-marker-not-a-production-secret".toByteArray()
        val key = Envelope.randomKey()
        val first = Envelope.seal(data, key, context)
        val second = Envelope.seal(data, key, context)
        assertFalse(first.contentEquals(second))
        assertFalse(first.toString(Charsets.ISO_8859_1).contains(data.toString(Charsets.UTF_8)))
        assertContentEquals(data, Envelope.open(first, key, context))
        key.fill(0)
    }

    @Test fun `every envelope byte is authenticated or validated`() {
        val key = Envelope.randomKey()
        val encrypted = Envelope.seal(ByteArray(100) { it.toByte() }, key, context)
        encrypted.indices.forEach { index ->
            val changed = encrypted.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            assertFailsWith<EnvelopeException>("byte $index") { Envelope.open(changed, key, context) }
        }
    }

    @Test fun `wrong key context truncation and appended bytes rejected`() {
        val key = Envelope.randomKey()
        val encrypted = Envelope.seal(byteArrayOf(), key, context)
        assertContentEquals(byteArrayOf(), Envelope.open(encrypted, key, context))
        assertFailsWith<EnvelopeException> { Envelope.open(encrypted, Envelope.randomKey(), context) }
        assertFailsWith<EnvelopeException> { Envelope.open(encrypted, key, "other-vault") }
        assertFailsWith<EnvelopeException> { Envelope.open(encrypted.dropLast(1).toByteArray(), key, context) }
        assertFailsWith<EnvelopeException> { Envelope.open(encrypted + byteArrayOf(1), key, context) }
    }

    @Test fun `password backup restores on independent keyless instance`() {
        val password = "a long test-only password 中文".toCharArray()
        val payload = ByteArray(2048) { (it % 251).toByte() }
        val first = Envelope.sealWithPassword(payload, password, "xallor:backup:v1")
        val second = Envelope.sealWithPassword(payload, password, "xallor:backup:v1")
        assertFalse(first.contentEquals(second))
        assertContentEquals(payload, Envelope.openWithPassword(first, password, "xallor:backup:v1"))
        assertFailsWith<EnvelopeException> { Envelope.openWithPassword(first, "wrong password".toCharArray(), "xallor:backup:v1") }
        assertFailsWith<EnvelopeException> { Envelope.openWithPassword(first, password, "xallor:cloud:v1") }
        password.fill('\u0000')
    }

    @Test fun `unbounded KDF parameters and mode confusion rejected before allocation`() {
        val encrypted = Envelope.seal(byteArrayOf(1), Envelope.randomKey(), context)
        val malicious = encrypted.copyOf().apply { this[5] = 1; this[6] = 0x7f; this[7] = 0xff.toByte() }
        assertFailsWith<EnvelopeException> { Envelope.openWithPassword(malicious, "password".toCharArray(), context) }
        assertFailsWith<EnvelopeException> { Envelope.openWithPassword(encrypted, "password".toCharArray(), context) }
        assertFailsWith<IllegalArgumentException> { Envelope.sealWithPassword(byteArrayOf(), "short".toCharArray(), context) }
    }
}
