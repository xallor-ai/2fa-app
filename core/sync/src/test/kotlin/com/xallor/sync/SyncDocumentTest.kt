package com.xallor.sync

import com.xallor.model.*
import com.xallor.vault.*
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class SyncDocumentTest {
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun token() = TokenEntry("GitHub", "private-label", SecretBytes(ByteArray(20) { 42 }), id = id(1))
    private val time = VaultTime(100, 100, "boot")

    @Test fun `projection holds entire batch during undo and strips expired undo secrets`() {
        VaultDocument(listOf(token()), listOf(TokenGroup(id(2), "Work"))).use { initial ->
            SyncDocument(initial.copyOwned()).use { base ->
                DeletionHistory.delete(initial, id(1), time).use { pending ->
                    assertFailsWith<UndoPendingException> { SyncProjection.fromLocal(pending, base, time) }
                    assertFailsWith<IllegalArgumentException> { SyncDocument(pending) }
                    DeletionHistory.undo(pending, pending.pendingUndo!!.operationId, time).use { undone ->
                        SyncProjection.fromLocal(undone, base, time).use { assertEquals(id(1), it.vault.entries.single().id) }
                    }
                    SyncProjection.fromLocal(pending, base, time.copy(elapsedMillis = 10100)).use { projected ->
                        assertNull(projected.vault.pendingUndo)
                        assertEquals(1, projected.vault.deletions.size)
                        assertFalse(SyncDocumentCodec.encode(projected).toString(Charsets.UTF_8).contains("private-label"))
                    }
                    pending.copyOwned(groups = emptyList()).use { noGroup ->
                        SyncProjection.fromLocal(noGroup, base, time.copy(bootId = "new-boot")).use { assertEquals(setOf(id(2)), it.deletedGroups) }
                    }
                }
            }
        }
    }

    @Test fun `wire round trip preserves extensions groups and finalized history with independent ownership`() {
        SyncDocument(VaultDocument(listOf(token()), extensions = buildJsonObject { putJsonObject("future") { put("x", true) } },
            deletions = listOf(TokenDeletion(id(3), id(4), 10))), setOf(id(5))).use { original ->
            val bytes = SyncDocumentCodec.encode(original)
            SyncDocumentCodec.decode(bytes).use { decoded ->
                assertContentEquals(bytes, SyncDocumentCodec.encode(decoded))
                decoded.copyOwned().use { copy -> decoded.close(); assertContentEquals(bytes, SyncDocumentCodec.encode(copy)) }
                assertEquals("SyncDocument([REDACTED])", decoded.toString())
            }
            assertEquals(42.toByte(), original.vault.entries.single().secret.useBytes { it.first() })
        }
    }

    @Test fun `malformed or undo carrying snapshots fail with generic errors`() {
        SyncDocument(VaultDocument()).use { empty ->
            val valid = SyncDocumentCodec.encode(empty).toString(Charsets.UTF_8)
            val bad = listOf("private-secret", valid.replace("\"version\":1", "\"version\":2"),
                valid.replace("\"deletedGroups\":[]", "\"deletedGroups\":[\"${id(1)}\",\"${id(1)}\"]"),
                valid.replace("\"deletedGroups\":[]", "\"deletedGroups\":[\"invalid\"]"),
                valid.dropLast(1) + ",\"unknown\":true}")
            bad.forEach { text -> assertEquals("Invalid sync document", assertFailsWith<SyncFormatException> {
                SyncDocumentCodec.decode(text.toByteArray())
            }.message) }
            assertFailsWith<SyncFormatException> { SyncDocumentCodec.decode(byteArrayOf(0xC3.toByte(), 0x28)) }
            assertFailsWith<SyncFormatException> { SyncDocumentCodec.decode(ByteArray(8 * 1024 * 1024 + 1)) }
        }
        VaultDocument(listOf(token())).use { source -> DeletionHistory.delete(source, id(1), time).use { pending ->
            val payload = "{\"version\":1,\"vault\":${VaultCodec.encode(pending).toString(Charsets.UTF_8)},\"deletedGroups\":[]}"
            assertFailsWith<SyncFormatException> { SyncDocumentCodec.decode(payload.toByteArray()) }
        } }
    }

    @Test fun `deleted groups cannot be revived or silently dropped in projection`() {
        SyncDocument(VaultDocument(), setOf(id(2))).use { base ->
            VaultDocument(listOf(token()), listOf(TokenGroup(id(2), "revived"))).use { local ->
                assertFailsWith<IllegalArgumentException> { SyncProjection.fromLocal(local, base, time) }
                assertEquals(42.toByte(), local.entries.single().secret.useBytes { it.first() })
            }
            VaultDocument().use { local -> SyncProjection.fromLocal(local, base, time).use { assertEquals(base.deletedGroups, it.deletedGroups) } }
        }
    }

    @Test fun `sync wrapper counts toward the same eight MiB plaintext limit`() {
        val overhead = VaultDocument(extensions = buildJsonObject { put("large", "") }).use { VaultCodec.encode(it).size }
        SyncDocument(VaultDocument(extensions = buildJsonObject { put("large", "a".repeat(8 * 1024 * 1024 - overhead)) })).use {
            assertFailsWith<SyncFormatException> { SyncDocumentCodec.encode(it) }
        }
    }

    @Test fun `projection never interprets unexplained absence as a valid deletion`() {
        SyncDocument(VaultDocument(listOf(token()))).use { base -> VaultDocument().use { local ->
            assertFailsWith<MergeInputException> { SyncProjection.fromLocal(local, base, time) }
        } }
    }
}
