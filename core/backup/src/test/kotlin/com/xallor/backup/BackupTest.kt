package com.xallor.backup

import com.xallor.crypto.EnvelopeException
import com.xallor.model.*
import com.xallor.otp.Totp
import com.xallor.vault.*
import kotlin.test.*

class BackupTest {
    @Test fun `backup excludes deleted snapshots and explicit restore uses a new identity without removing history`() {
        val time = VaultTime(1000, 1000, "boot")
        VaultDocument(listOf(TokenEntry("GitHub", "deleted", SecretBytes(ByteArray(20) { 5 })))).use { source ->
            val id = source.entries.single().id
            DeletionHistory.delete(source, id, time).use { deleted ->
                val backup = BackupService.export(deleted, "public test backup".toCharArray())
                BackupService.decrypt(backup, "public test backup".toCharArray()).use { exported ->
                    assertTrue(exported.entries.isEmpty()); assertTrue(exported.deletions.isEmpty()); assertNull(exported.pendingUndo)
                }
                BackupService.preview(deleted, source, setOf(id)).use { preview ->
                    assertNotEquals(id, preview.document.entries.single().id)
                    assertEquals(deleted.deletions, preview.document.deletions)
                    assertNotNull(preview.document.pendingUndo)
                    DeletionHistory.undo(preview.document, preview.document.pendingUndo!!.operationId, time).use { undone ->
                        assertEquals(1, undone.entries.size); assertNull(undone.pendingUndo)
                    }
                }
                deleted.pendingUndo!!.token.secret.useBytes { assertEquals(20, it.size) }
            }
        }
    }

    @Test fun `independent document restore reproduces codes and preserves groups`() {
        val group = TokenGroup(name = "工作")
        VaultDocument(listOf(TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 1 }), groupId = group.id)), listOf(group)).use { source ->
            val bytes = BackupService.export(source, "strong test password".toCharArray())
            BackupService.decrypt(bytes, "strong test password".toCharArray()).use { decrypted ->
                VaultDocument().use { empty ->
                    BackupService.preview(empty, decrypted, decrypted.entries.map { it.id }.toSet()).use { preview ->
                        assertEquals(1, preview.added)
                        assertEquals(source.groups, preview.document.groups)
                        val expected = source.entries.single()
                        val actual = preview.document.entries.single()
                        assertEquals(Totp.generate(expected.secret, expected.parameters, 100), Totp.generate(actual.secret, actual.parameters, 100))
                    }
                }
            }
            assertFailsWith<EnvelopeException> { BackupService.decrypt(bytes, "wrong password".toCharArray()) }
        }
    }

    @Test fun `same id different secret retained with new id and group conflict remapped`() {
        val group = TokenGroup(name = "工作")
        val token = TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 1 }), groupId = group.id)
        VaultDocument(listOf(token), listOf(group)).use { current ->
            val changed = TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 2 }), id = token.id, groupId = group.id)
            VaultDocument(listOf(changed), listOf(group.copy(name = "个人"))).use { incoming ->
                BackupService.preview(current, incoming, setOf(changed.id)).use { preview ->
                    assertEquals(2, preview.document.entries.size)
                    assertEquals(1, preview.remappedGroups)
                    assertNotEquals(token.id, preview.document.entries.last().id)
                    assertNotEquals(group.id, preview.document.entries.last().groupId)
                    assertEquals(1, current.entries.size)
                }
                token.secret.useBytes { assertEquals(1.toByte(), it[0]) }
            }
        }
    }

    @Test fun `reimport identical credential does not duplicate and preview cancellation does not close source`() {
        VaultDocument(listOf(TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 1 })))).use { source ->
            BackupService.preview(source, source, source.entries.map { it.id }.toSet()).use { preview ->
                assertEquals(0, preview.added)
                assertEquals(1, preview.duplicates)
                assertEquals(1, preview.document.entries.size)
            }
            source.entries.single().secret.useBytes { assertEquals(20, it.size) }
        }
    }
}
