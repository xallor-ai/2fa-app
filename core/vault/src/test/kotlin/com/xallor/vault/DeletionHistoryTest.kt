package com.xallor.vault

import com.xallor.model.*
import com.xallor.otp.Totp
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.util.UUID
import kotlin.test.*

class DeletionHistoryTest {
    private val now = VaultTime(1700000000000, 50000, "boot-4")
    private fun source(): VaultDocument {
        val group = TokenGroup(name = "Work")
        return VaultDocument(listOf(TokenEntry("GitHub", "original", SecretBytes("12345678901234567890".toByteArray()),
            OtpParameters(OtpAlgorithm.SHA256, 8, 60), accountAlias = "alias", groupId = group.id, iconId = "github")), listOf(group),
            buildJsonObject { put("future", 7) })
    }
    private fun reopen(doc: VaultDocument): VaultDocument {
        val encoded = VaultCodec.encode(doc)
        return try { VaultCodec.decode(encoded) } finally { encoded.fill(0) }
    }

    @Test fun `delete commits tombstone and owned snapshot and reopen can undo with identical identity`() {
        source().use { original ->
            val token = original.entries.single()
            val expected = Totp.generate(token.secret, token.parameters, 100)
            DeletionHistory.delete(original, token.id, now).use { deleted ->
                assertTrue(deleted.entries.isEmpty())
                assertEquals(token.id, deleted.deletions.single().tokenId)
                assertEquals(now.wallMillis, deleted.deletions.single().deletedAtMillis)
                assertEquals(10000L, deleted.pendingUndo!!.remainingMillis(now))
                assertTrue(DeletionHistory.readyDeletions(deleted, now).isEmpty())
                reopen(deleted).use { opened ->
                    DeletionHistory.undo(opened, opened.pendingUndo!!.operationId, now.copy(elapsedMillis = 59999)).use { restored ->
                        val actual = restored.entries.single()
                        assertEquals(token.id, actual.id); assertEquals("alias", actual.accountAlias)
                        assertEquals(token.iconId, actual.iconId); assertEquals(token.groupId, actual.groupId)
                        assertEquals(expected, Totp.generate(actual.secret, actual.parameters, 100))
                        assertEquals(original.extensions, restored.extensions)
                        assertTrue(restored.deletions.isEmpty()); assertNull(restored.pendingUndo)
                    }
                }
                token.secret.useBytes { assertEquals(20, it.size) }
                assertFalse(deleted.pendingUndo.toString().contains("original"))
            }
        }
    }

    @Test fun `deadline reboot and monotonic reversal cannot extend undo even with wall clock changes`() {
        source().use { original -> DeletionHistory.delete(original, original.entries.single().id, now).use { deleted ->
            assertEquals(9000L, deleted.pendingUndo!!.remainingMillis(now.copy(wallMillis = 0, elapsedMillis = 51000)))
            listOf(now.copy(elapsedMillis = 60000), now.copy(elapsedMillis = 500), now.copy(bootId = "boot-5"), now.copy(elapsedMillis = Long.MAX_VALUE)).forEach { time ->
                assertEquals(0L, deleted.pendingUndo.remainingMillis(time))
                DeletionHistory.undo(deleted, deleted.pendingUndo.operationId, time).use { result ->
                    assertTrue(result.entries.isEmpty()); assertNull(result.pendingUndo)
                    assertEquals(deleted.deletions, result.deletions)
                    assertEquals(deleted.deletions, DeletionHistory.readyDeletions(result, time))
                }
            }
            DeletionHistory.undo(deleted, UUID.randomUUID().toString(), now).use { assertNotNull(it.pendingUndo) }
        } }
        VaultDocument().use { DeletionHistory.undo(it, UUID.randomUUID().toString(), now).use { doc -> assertTrue(doc.entries.isEmpty()) } }
    }

    @Test fun `next delete supersedes undo and stale button cannot restore earlier deletion`() {
        source().use { one ->
            TokenEntry("Other", "second", SecretBytes(ByteArray(20) { 2 })).use { second ->
                one.copyOwned(entries = one.entries + second).use { original ->
                    DeletionHistory.delete(original, original.entries.first().id, now).use { first ->
                        val firstOperation = first.pendingUndo!!.operationId
                        DeletionHistory.delete(first, second.id, now.copy(elapsedMillis = 51000)).use { next ->
                            assertEquals(2, next.deletions.size)
                            assertEquals(listOf(firstOperation), DeletionHistory.readyDeletions(next, now.copy(elapsedMillis = 52000)).map { it.operationId })
                            DeletionHistory.undo(next, firstOperation, now.copy(elapsedMillis = 52000)).use { unchanged ->
                                assertTrue(unchanged.entries.isEmpty()); assertEquals(second.id, unchanged.pendingUndo!!.token.id)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun `group changes preserve history and undo deleted group member goes to ungrouped`() {
        source().use { original -> DeletionHistory.delete(original, original.entries.single().id, now).use { deleted ->
            GroupOperations.save(deleted, original.groups.single().id, "New").use { renamed ->
                assertEquals(deleted.deletions, renamed.deletions)
                GroupOperations.delete(renamed, original.groups.single().id).use { ungrouped ->
                    DeletionHistory.undo(ungrouped, ungrouped.pendingUndo!!.operationId, now).use { restored ->
                        assertNull(restored.entries.single().groupId)
                    }
                }
            }
        } }
    }

    @Test fun `readding same credential never duplicates it through undo`() {
        source().use { original -> DeletionHistory.delete(original, original.entries.single().id, now).use { deleted ->
            TokenEntry("Renamed", "new", SecretBytes("12345678901234567890".toByteArray()), original.entries.single().parameters).use { new ->
                deleted.copyOwned(entries = listOf(new)).use { readded ->
                    DeletionHistory.undo(readded, readded.pendingUndo!!.operationId, now).use { restored ->
                        assertEquals(new.id, restored.entries.single().id)
                        assertNull(restored.pendingUndo); assertEquals(deleted.deletions, restored.deletions)
                    }
                }
            }
        } }
    }

    @Test fun `v1 migration and v2 invalid history fail closed without exposing token data`() {
        source().use { original ->
            assertTrue(VaultCodec.encode(original).decodeToString().contains("\"version\":1"))
            DeletionHistory.delete(original, original.entries.single().id, now).use { deleted ->
                val json = VaultCodec.encode(deleted).decodeToString()
                assertTrue(json.contains("\"version\":2"))
                listOf(json.replace("\"version\":2", "\"version\":1"), json.replace("\"version\":2", "\"version\":3"),
                    json.replace("\"startedElapsedMillis\":50000", "\"startedElapsedMillis\":-1"),
                    json.replace("\"deletedAtMillis\":1700000000000", "\"deletedAtMillis\":-1"),
                    json.replace("boot-4", ""), json.replace(deleted.deletions.single().operationId, "invalid-id")
                ).forEach { input ->
                    val error = assertFailsWith<VaultFormatException> { VaultCodec.decode(input.toByteArray()) }
                    assertNull(error.cause); assertFalse(error.toString().contains("original"))
                }
            }
        }
    }

    @Test fun `encrypted transaction survives close and expiry persists without resurrecting entry`() {
        val file = Files.createTempDirectory("deletion-test").resolve("vault.bin")
        val key = ByteArray(32) { 3 }
        source().use { original ->
            EncryptedFileStore(file, key, "test:delete").use { store ->
                store.update { VaultCodec.encode(original) }
                store.update { bytes -> VaultCodec.decode(bytes!!).use { old -> DeletionHistory.delete(old, old.entries.single().id, now).use(VaultCodec::encode) } }
            }
            assertFalse(Files.readAllBytes(file).decodeToString().contains("original"))
            EncryptedFileStore(file, key, "test:delete").use { store ->
                store.update { bytes -> VaultCodec.decode(bytes!!).use { old -> DeletionHistory.expire(old, now.copy(elapsedMillis = 60000)).use(VaultCodec::encode) } }
                VaultCodec.decode(store.read()!!).use { assertTrue(it.entries.isEmpty()); assertNull(it.pendingUndo); assertEquals(1, it.deletions.size) }
            }
        }
        key.fill(0)
        Files.delete(file); Files.deleteIfExists(file.resolveSibling("vault.bin.lock")); Files.delete(file.parent)
    }

    @Test fun `history invariants limits and copy failures are rejected`() {
        source().use { original ->
            val token = original.entries.single()
            val deletion = TokenDeletion(token.id, UUID.randomUUID().toString(), 0)
            assertFailsWith<IllegalArgumentException> { VaultDocument(original.entries, original.groups, deletions = listOf(deletion)) }
            assertFailsWith<IllegalArgumentException> { VaultDocument(deletions = listOf(deletion, deletion)) }
            assertFailsWith<IllegalArgumentException> { VaultDocument(deletions = listOf(deletion, deletion.copy(tokenId = UUID.randomUUID().toString()))) }
            assertFailsWith<IllegalArgumentException> { VaultDocument(pendingUndo = PendingUndo(token, deletion.operationId, 0, "boot")) }
            assertFailsWith<IllegalArgumentException> { VaultDocument(deletions = (0..10000).map { TokenDeletion(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 0) }) }
            assertFailsWith<IllegalArgumentException> { DeletionHistory.delete(original, UUID.randomUUID().toString(), now) }
            assertFailsWith<IllegalArgumentException> { original.copyOwned(groups = emptyList()) }
            token.secret.useBytes { assertEquals(20, it.size) }
        }
        val token = TokenEntry("Test", "closed", SecretBytes(ByteArray(20)))
        VaultDocument(listOf(token)).use { doc -> token.close(); assertFailsWith<IllegalStateException> { doc.copyOwned() } }
        assertFailsWith<IllegalArgumentException> { VaultTime(-1, 0, "boot") }
    }
}
