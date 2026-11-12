package com.xallor.vault

import com.xallor.model.*
import com.xallor.otp.Totp
import kotlinx.serialization.json.*
import kotlin.test.*

class VaultCodecTest {
    @Test fun `backup codec preserves stable IDs groups aliases parameters and unknown extension`() {
        val group = TokenGroup(name = "工作", order = 2)
        val entry = TokenEntry("GitHub", "original", SecretBytes(ByteArray(20)),
            OtpParameters(OtpAlgorithm.SHA256, 8, 60), accountAlias = "本地别名", groupId = group.id, iconId = "github")
        val extension = buildJsonObject { put("future-provider", buildJsonObject { put("version", 99) }) }
        VaultDocument(listOf(entry), listOf(group), extension).use { original ->
            val bytes = VaultCodec.encode(original)
            VaultCodec.decode(bytes).use { restored ->
                assertEquals(original.groups, restored.groups)
                assertEquals(extension, restored.extensions)
                val token = restored.entries.single()
                assertEquals(entry.id, token.id)
                assertEquals(entry.accountLabel, token.accountLabel)
                assertEquals(entry.accountAlias, token.accountAlias)
                assertEquals(entry.iconId, token.iconId)
                assertEquals(entry.groupId, token.groupId)
                assertEquals(Totp.generate(entry.secret, entry.parameters, 123), Totp.generate(token.secret, token.parameters, 123))
            }
            bytes.fill(0)
        }
    }

    @Test fun `future version damaged and invalid metadata fail without leaking content`() {
        val inputs = listOf("{", "{}", "{\"version\":2}", "{\"secret\":\"sensitive-test-marker\"}", "{\"entries\":[{}]}")
        inputs.forEach { text ->
            val error = assertFailsWith<VaultFormatException> { VaultCodec.decode(text.toByteArray()) }
            assertNull(error.cause)
            assertFalse(error.toString().contains("sensitive-test-marker"))
        }
        assertFailsWith<VaultFormatException> { VaultCodec.decode(byteArrayOf(0xff.toByte())) }
    }

    @Test fun `empty vault is explicit and duplicate identities forbidden`() {
        VaultDocument().use { original ->
            VaultCodec.decode(VaultCodec.encode(original)).use { assertTrue(it.entries.isEmpty()) }
        }
        val entry = TokenEntry("", "a", SecretBytes(ByteArray(20)))
        try { assertFailsWith<IllegalArgumentException> { VaultDocument(listOf(entry, entry)) } }
        finally { entry.close() }
    }
}
