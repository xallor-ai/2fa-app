package com.xallor.importer

import com.xallor.model.*
import com.xallor.otp.Totp
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.*

class OtpUriTest {
    private val base = "otpauth://totp/GitHub:alex-dev?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"

    @Test fun `Google sample with defaults`() {
        OtpUri.parse(base).use {
            assertEquals("GitHub", it.issuer)
            assertEquals("alex-dev", it.accountLabel)
            assertEquals(OtpParameters(), it.parameters)
        }
    }

    @Test fun `percent encoded Unicode and literal plus round trip`() {
        val uri = "otpauth://totp/%E5%B7%A5%E4%BD%9C%3Auser%2Btag%40example.com?secret=jbswy3dpehpk3pxp&issuer=%E5%B7%A5%E4%BD%9C&algorithm=SHA256&digits=8&period=60"
        OtpUri.parse(uri).use { entry ->
            assertEquals("工作", entry.issuer)
            assertEquals("user+tag@example.com", entry.accountLabel)
            OtpUri.parse(OtpUri.export(entry)).use { restored ->
                assertEquals(entry.accountLabel, restored.accountLabel)
                assertEquals(entry.parameters, restored.parameters)
                assertEquals(Totp.generate(entry.secret, entry.parameters, 59), Totp.generate(restored.secret, restored.parameters, 59))
            }
        }
        OtpUri.parse(base.replace("alex-dev", "user+tag")).use { assertEquals("user+tag", it.accountLabel) }
    }

    @Test fun `export uses source label rather than editable alias`() {
        TokenEntry("GitHub", "original", SecretBytes(ByteArray(20)), accountAlias = "my-account").use {
            OtpUri.parse(OtpUri.export(it)).use { restored -> assertEquals("original", restored.accountLabel) }
        }
    }

    @TestFactory fun rejectMalformedWithoutSensitiveError() = listOf(
        base.replace("totp", "hotp"), base.replace("otpauth:", "https:"),
        "$base&digits=7", "$base&digits=", "$base&period=0", "$base&period=99999999999999999",
        "$base&algorithm=MD5", "$base&counter=1", "$base&secret=JBSWY3DPEHPK3PXP",
        base.replace("issuer=GitHub", "issuer=Other"), base.replace("alex-dev", ""),
        base.replace("alex-dev", "bad%0Aname"), base.replace("alex-dev", "%FF"),
        base.replace("alex-dev", "%xx"), base.replace("alex-dev", "a:b"),
        base.replace("JBSWY3DPEHPK3PXP", "MY"), base.replace("JBSWY3DPEHPK3PXP", "not-a-secret"),
        "$base#fragment", base.replace("totp/", "user@totp/"), base.replace("totp/", "totp:123/"),
    ).mapIndexed { index, uri -> dynamicTest("Reject malformed URI $index") {
        val failure = assertFailsWith<ImportException> { OtpUri.parse(uri) }
        assertNull(failure.cause)
        assertFalse(failure.toString().contains("JBSWY"))
        assertFalse(failure.toString().contains("alex-dev"))
    } }

    @Test fun `oversized URI rejected before parsing`() {
        assertEquals(ImportError.TOO_LARGE, assertFailsWith<ImportException> { OtpUri.parse("a".repeat(32769)) }.error)
    }

    @Test fun `no issuer remains valid and unknown parameter does not trigger network`() {
        OtpUri.parse("otpauth://totp/account?secret=JBSWY3DPEHPK3PXP&image=https%3A%2F%2Fexample.com").use {
            assertEquals("", it.issuer)
            assertEquals("account", it.accountLabel)
        }
    }
}
