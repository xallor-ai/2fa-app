package com.xallor.protocol

import kotlin.test.*

class AccountKeyBundleTest {
    private val scope = AccountScope("11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222")
    private val bundle = AccountKeyBundle(scope, PasswordParameters(WireBytes.encode(ByteArray(32))),
        "33333333-3333-4333-8333-333333333333", WireBytes.encode(ByteArray(90)), WireBytes.encode(ByteArray(90)))

    @Test fun `bounded wire bundle round trips without secret fields`() {
        val bytes = AccountKeyCodec.encode(bundle)
        assertTrue(bytes.size < AccountKeyCodec.MAX_BYTES)
        assertEquals(bundle, AccountKeyCodec.decode(bytes))
        assertEquals("AccountKeyBundle([REDACTED])", bundle.toString())
        assertEquals(bundle.hashCode(), AccountKeyCodec.decode(bytes).hashCode())
        assertEquals(scope, bundle.component1())
    }

    @Test fun `malformed version profile lengths encoding and unknown fields fail closed`() {
        val text = AccountKeyCodec.encode(bundle).toString(Charsets.UTF_8)
        val variants = listOf("", "null", "[]", "{}", text.dropLast(1),
            text.replace("\"version\":1", "\"version\":2"),
            text.replace(PasswordParameters.PROFILE, "argon2id-m999999999-t1"),
            text.replace("\"scope\":", "\"unexpected\":0,\"scope\":"),
            text.replace(bundle.password.salt, "x"),
            text.replace(bundle.passwordWrap, "sensitive-invalid-wrap"))
        for (variant in variants) {
            val failure = assertFailsWith<IllegalArgumentException> { AccountKeyCodec.decode(variant.toByteArray()) }
            assertEquals("Invalid account key bundle", failure.message)
            assertNull(failure.cause)
        }
        assertFailsWith<IllegalArgumentException> { AccountKeyCodec.decode(ByteArray(4097)) }
        assertFailsWith<IllegalArgumentException> { AccountKeyCodec.decode(byteArrayOf(0xc0.toByte(), 0xaf.toByte())) }
        assertFailsWith<IllegalArgumentException> { bundle.copy(version = 0) }
        assertFailsWith<IllegalArgumentException> { bundle.copy(recoveryWrap = "x") }
    }

    @Test fun `binary encoding requires canonical base64url without padding`() {
        for (size in listOf(1, 2, 32, 90, 4096)) {
            val data = ByteArray(size) { it.toByte() }
            assertContentEquals(data, WireBytes.decode(WireBytes.encode(data), size))
        }
        for ((value, size) in listOf("AA=" to 1, "/w" to 1, "__" to 1, "?x" to 1, "AA" to 0, "x" to 4097)) {
            val failure = assertFailsWith<IllegalArgumentException> { WireBytes.decode(value, size) }
            assertFalse(failure.toString().contains(value.takeIf { it.length > 2 } ?: "secret-marker"))
        }
    }

    @Test fun `identity rejects UUID shorthand case changes and arbitrary labels`() {
        for (id in listOf("1-1-1-1-1", "AAAAAAAA-1111-4111-8111-111111111111", "account@example.com", "g1111111-1111-4111-8111-111111111111")) {
            assertFailsWith<IllegalArgumentException> { AccountScope(id, scope.vaultId) }
            assertFailsWith<IllegalArgumentException> { bundle.copy(recoveryId = id) }
        }
        assertFailsWith<IllegalArgumentException> { AccountScope(scope.accountId, "") }
    }
}
