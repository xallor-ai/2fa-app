package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.protocol.*
import com.xallor.vault.VaultDocument
import java.util.UUID
import org.junit.jupiter.api.Test
import kotlin.test.*

class SyncEncryptionTest {
    @Test fun `production bridge binds scope epoch revision and rejects malformed decrypted snapshots`() {
        val scope = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val version = SyncVersion(UUID.randomUUID().toString(), 1, 0)
        val password = "public-test-password".toCharArray()
        try { AccountKeys.enroll(scope, password).use { enrollment -> SyncDocument(VaultDocument()).use { document ->
            val key = enrollment.vaultKey
            val initial = SyncHead(scope, version, true)
            SyncEncryption.open(SyncSnapshot(initial), key).use { assertTrue(it.vault.entries.isEmpty()) }
            val prepared = SyncEncryption.prepare(document, key, version)
            val snapshot = SyncSnapshot(initial.copy(version = version.copy(revision = 1)), prepared.ciphertext)
            SyncEncryption.open(snapshot, key).use { assertContentEquals(SyncDocumentCodec.encode(document), SyncDocumentCodec.encode(it)) }
            enrollment.recoveryKey.unlock(enrollment.bundle).use { restoredKey ->
                SyncEncryption.open(snapshot, restoredKey).use { assertTrue(it.vault.entries.isEmpty()) }
            }
            assertFailsWith<IllegalArgumentException> { SyncEncryption.prepare(document, key, version.copy(revision = Long.MAX_VALUE)) }
            assertFailsWith<IllegalArgumentException> { SyncEncryption.prepare(document, key, version.copy(revision = MAX_JSON_SAFE_INTEGER)) }
            assertFailsWith<IllegalArgumentException> { SyncEncryption.prepare(document, key, version, "invalid") }
            assertFailsWith<IllegalArgumentException> { SyncEncryption.open(snapshot.copy(head = snapshot.head.copy(
                scope = scope.copy(accountId = UUID.randomUUID().toString()))), key) }
            assertFails { SyncEncryption.open(snapshot.copy(head = snapshot.head.copy(version = version.copy(revision = 2))), key) }
            assertFails { SyncEncryption.open(snapshot.copy(head = snapshot.head.copy(version = version.copy(epoch = 2, revision = 1))), key) }
            val corrupted = SyncPayload.decode(snapshot.ciphertext!!).also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            assertFails { SyncEncryption.open(snapshot.copy(ciphertext = SyncPayload.encode(corrupted)), key) }
            val invalid = key.sealSnapshot("not a sync document".toByteArray(), 1, 1)
            assertFailsWith<SyncFormatException> { SyncEncryption.open(snapshot.copy(ciphertext = SyncPayload.encode(invalid)), key) }
        } } } finally { password.fill('\u0000') }
    }
}
