package com.xallor.server

import com.xallor.protocol.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class ConfigurationTest {
    @TempDir lateinit var directory: Path
    @Test fun `configuration refuses silent insecure deployment and wrong secret files`() {
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(emptyMap()) }
        val base = mapOf("XALLOR_SERVER_SECRET_FILE" to directory.resolve("key").toString(),"XALLOR_SMTP_HOST" to "smtp.example.test")
        val defaults = ServerConfig.environment(base)
        assertEquals(8787,defaults.port); assertTrue(defaults.smtp.startTls)
        assertEquals("ServerConfig([REDACTED])",defaults.toString()); assertEquals("SmtpSettings([REDACTED])",defaults.smtp.toString())
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(base + ("XALLOR_BIND" to "0.0.0.0")) }
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(base + ("XALLOR_SMTP_STARTTLS" to "false")) }
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(base + ("XALLOR_ALLOW_LOCAL_SMTP" to "yes")) }
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(base + ("XALLOR_PORT" to "65536")) }
        assertFailsWith<IllegalArgumentException> { ServerConfig.environment(base + ("XALLOR_SMTP_USER" to "user")) }
        val configured = ServerConfig.environment(base + mapOf("XALLOR_BIND" to "0.0.0.0","XALLOR_TRUST_TLS_PROXY" to "true",
            "XALLOR_SMTP_USER" to "user","XALLOR_SMTP_PASSWORD" to "test-only-password"))
        assertEquals("user",configured.smtp.username); assertFalse(configured.toString().contains("test-only-password"))
        Files.write(defaults.secretFile,ByteArray(32))
        assertEquals(32,defaults.readSecret().size)
        Files.write(defaults.secretFile,ByteArray(31))
        assertFailsWith<IllegalArgumentException> { defaults.readSecret() }
        assertFailsWith<IllegalArgumentException> { SmtpSettings("",0,"sender@example.test") }
        ServiceFixture(directory.resolve("fixture")).use { f ->
            val tls = SmtpMailSender(SmtpSettings("127.0.0.1",f.inbox.port,"sender@example.test",startTls=true))
            status(503) { tls.sendCode("alice@example.test","123456",EmailPurpose.LOGIN) }
            f.clock.set(-1)
            assertFailsWith<IllegalStateException> { f.service.now() }
        }
    }
}
