package com.xallor.vault

import com.xallor.model.*
import com.xallor.otp.Totp
import kotlinx.serialization.json.*
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import kotlin.test.*

class GroupOperationsTest {
    @TempDir lateinit var directory: Path

    @Test fun `rename preserves identity members and order and result owns its secrets`() {
        val group = TokenGroup(name = "Work", order = 3)
        val entry = token(group.id)
        VaultDocument(listOf(entry), listOf(group)).use { original ->
            GroupOperations.save(original, group.id, "  项目  ").use { updated ->
                assertEquals(group.copy(name = "项目"), updated.groups.single())
                assertTokenUnchanged(entry, updated.entries.single(), group.id)
                assertEquals("Work", original.groups.single().name)
            }
            // Closing the result must not close the input's secret.
            assertEquals(6, Totp.generate(entry.secret, entry.parameters, 100).length)
        }
    }

    @Test fun `delete moves only members to ungrouped and persists all other data`() {
        val group = TokenGroup(name = "Work")
        val other = TokenGroup(name = "Personal", order = 1)
        val entries = listOf(token(group.id), token(other.id), token(null))
        val extensions = buildJsonObject { put("future", "preserved") }
        val file = directory.resolve("vault.bin")
        VaultDocument(entries, listOf(group, other), extensions).use { original ->
            EncryptedFileStore(file, ByteArray(32) { 7 }, "group-test").use { store ->
                store.update { VaultCodec.encode(original) }
                store.update { bytes -> VaultCodec.decode(bytes!!).use { source ->
                    GroupOperations.delete(source, group.id).use(VaultCodec::encode)
                } }
                val bytes = store.read()!!
                try { VaultCodec.decode(bytes).use { restored ->
                    assertEquals(listOf(other), restored.groups)
                    assertEquals(extensions, restored.extensions)
                    assertEquals(3, restored.entries.size)
                    entries.zip(restored.entries).forEach { (before, after) ->
                        assertTokenUnchanged(before, after, before.groupId?.takeUnless { it == group.id })
                    }
                } } finally { bytes.fill(0) }
            }
            assertEquals(group.id, original.entries.first().groupId)
        }
    }

    @Test fun `creation trims names and rejects duplicate reserved invalid or excessive groups`() {
        VaultDocument().use { empty ->
            GroupOperations.save(empty, null, " Work ").use { first ->
                assertEquals("Work", first.groups.single().name)
                assertEquals(0, first.groups.single().order)
                for (duplicate in listOf("work", "WORK", " Work "))
                    assertEquals(GroupError.DUPLICATE_NAME, assertFailsWith<GroupOperationException> { GroupOperations.save(first, null, duplicate) }.reason)
                assertNull(GroupOperations.nameError(first.groups, "Work", first.groups.single().id))
            }
            for (invalid in listOf("", " ", "long".repeat(4), "bad\nname"))
                assertEquals(GroupError.INVALID_NAME, assertFailsWith<GroupOperationException> { GroupOperations.save(empty, null, invalid) }.reason)
            for (reserved in listOf("全部", " 未分组 "))
                assertEquals(GroupError.RESERVED_NAME, assertFailsWith<GroupOperationException> { GroupOperations.save(empty, null, reserved) }.reason)
        }
        VaultDocument(groups = (1..100).map { TokenGroup(name = "Group $it") }).use { full ->
            assertEquals(GroupError.LIMIT_REACHED, assertFailsWith<GroupOperationException> { GroupOperations.save(full, null, "Extra") }.reason)
        }
    }

    @Test fun `unknown identity or validation failure leaves encrypted file untouched`() {
        val file = directory.resolve("vault.bin")
        val group = TokenGroup(name = "Work")
        VaultDocument(groups = listOf(group)).use { original ->
            EncryptedFileStore(file, ByteArray(32) { 8 }, "group-test").use { store ->
                store.update { VaultCodec.encode(original) }
                val before = Files.readAllBytes(file)
                assertFailsWith<GroupOperationException> { store.update { bytes -> VaultCodec.decode(bytes!!).use {
                    GroupOperations.save(it, "missing", "Changed").use(VaultCodec::encode)
                } } }
                assertContentEquals(before, Files.readAllBytes(file))
                assertEquals(GroupError.NOT_FOUND, assertFailsWith<GroupOperationException> { GroupOperations.delete(original, "missing") }.reason)
            }
        }
    }

    @Test fun `failed copy does not invalidate original tokens already copied`() {
        val valid = token(null)
        val closed = token(null).apply { close() }
        VaultDocument(listOf(valid, closed)).use { original ->
            assertFailsWith<IllegalStateException> { GroupOperations.save(original, null, "Work") }
            valid.secret.useBytes { assertEquals(20, it.size) }
        }
    }

    private fun token(group: String?) = TokenEntry("GitHub", "original-user", SecretBytes(ByteArray(20) { 4 }),
        accountAlias = "alias", groupId = group, iconId = "github")

    private fun assertTokenUnchanged(before: TokenEntry, after: TokenEntry, expectedGroup: String?) {
        assertEquals(before.id, after.id)
        assertEquals(before.issuer, after.issuer)
        assertEquals(before.accountLabel, after.accountLabel)
        assertEquals(before.accountAlias, after.accountAlias)
        assertEquals(before.iconId, after.iconId)
        assertEquals(before.parameters, after.parameters)
        assertEquals(expectedGroup, after.groupId)
        assertEquals(Totp.generate(before.secret, before.parameters, 123456), Totp.generate(after.secret, after.parameters, 123456))
    }
}
