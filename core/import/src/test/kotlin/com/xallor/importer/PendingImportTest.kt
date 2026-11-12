package com.xallor.importer

import java.util.Base64
import kotlin.test.*

class PendingImportTest {
    private fun integer(field: Int, value: Int) = byteArrayOf((field * 8).toByte(), value.toByte())
    private fun field(field: Int, value: ByteArray) = byteArrayOf((field * 8 + 2).toByte(), value.size.toByte()) + value
    private fun page(index: Int, batch: Int = 42, type: Int = 2): String {
        val token = field(1, "12345678901234567890".toByteArray()) + field(2, "GitHub:user-$index".toByteArray()) +
            field(3, "GitHub".toByteArray()) + integer(4, 1) + integer(5, 1) + integer(6, type)
        val payload = field(1, token) + integer(2, 1) + integer(3, 2) + integer(4, index) + integer(5, batch)
        return "otpauth-migration://offline?data=" + Base64.getEncoder().encodeToString(payload)
    }

    @Test fun `multi page preview is complete only after all pages and deduplicates within batch`() {
        PendingImport(true).use { session ->
            session.accept(page(1)); session.accept(page(1))
            assertEquals(1, session.received); assertEquals(2, session.expected)
            assertFalse(session.complete)
            assertFailsWith<IllegalStateException> { session.copyTokens() }
            assertFailsWith<ImportException> { session.accept(page(0, batch = 43)) }
            assertEquals(1, session.received)
            session.accept(page(0))
            assertTrue(session.complete)
            assertEquals(listOf(false, true), session.rows(emptyList()).map { it.duplicate })
            val tokens = session.copyTokens()
            try {
                assertEquals(listOf(true, true), session.rows(tokens).map { it.duplicate })
                session.accept("ignored after complete")
                session.close()
                tokens.first().secret.useBytes { assertEquals(20, it.size) }
                assertFailsWith<IllegalStateException> { session.rows(emptyList()) }
            } finally { tokens.forEach { it.close() } }
        }
    }

    @Test fun `unsupported entries counted and cancellation rejects later scans`() {
        val session = PendingImport(true)
        session.accept(page(0)); session.accept(page(1, type = 1))
        assertEquals(mapOf(MigrationSkip.UNSUPPORTED_TYPE to 1), session.skipped)
        assertEquals(1, session.rows(emptyList()).size)
        session.close()
        assertFalse(session.complete)
        assertEquals(0, session.received)
        assertFailsWith<IllegalStateException> { session.accept(page(0)) }
    }

    @Test fun `single standard URI uses the same preview and owns copies`() {
        PendingImport(false).use { session ->
            assertFailsWith<ImportException> { session.accept("https://example.com") }
            session.accept("otpauth://totp/Test:user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Test")
            assertTrue(session.complete); assertEquals(1, session.expected)
            assertFalse(session.rows(emptyList()).single().duplicate)
            assertTrue(session.skipped.isEmpty())
            session.copyTokens().forEach { it.close() }
        }
    }
    @Test fun `standard scan keeps explicit matching issuer provenance without retaining URI`() {
        val secret="?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        PendingImport(false).use { session ->
            session.accept("otpauth://totp/GitHub%3Aoctocat$secret&issuer=GitHub")
            assertEquals("GitHub",session.standardIssuerPrefix)
            session.accept("ignored");assertEquals("GitHub",session.standardIssuerPrefix)
            session.close();assertNull(session.standardIssuerPrefix)
        }
        for (uri in listOf("otpauth://totp/GitHub:octocat$secret", "otpauth://totp/octocat$secret&issuer=GitHub")) {
            PendingImport(false).use { it.accept(uri);assertNull(it.standardIssuerPrefix) }
        }
        PendingImport(true).use { it.accept(page(0));assertNull(it.standardIssuerPrefix) }
        val parsed=OtpUri.parseWithMetadata("otpauth://totp/GitHub:octocat$secret&issuer=GitHub")
        parsed.token.use { assertEquals("GitHub",parsed.parameterIssuer);assertFalse(parsed.toString().contains("octocat")) }
    }
}
