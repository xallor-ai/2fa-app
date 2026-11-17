package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.*
import com.xallor.vault.VaultDocument
import java.util.UUID

/** Production snapshot codec and AEAD bridge, shared by Android and integration tests. */
object SyncEncryption {
    fun prepare(document: SyncDocument, key: AccountVaultKey, expected: SyncVersion,
        operationId: String = UUID.randomUUID().toString()): SyncWrite {
        UUID.fromString(operationId)
        require(expected.revision < MAX_JSON_SAFE_INTEGER) { "Sync revision exhausted" }
        val raw = SyncDocumentCodec.encode(document)
        try {
            val encrypted = key.sealSnapshot(raw, expected.epoch, expected.revision + 1)
            return try { SyncWrite(expected, operationId, SyncPayload.encode(encrypted)) } finally { encrypted.fill(0) }
        } finally { raw.fill(0) }
    }

    fun open(snapshot: SyncSnapshot, key: AccountVaultKey): SyncDocument {
        require(snapshot.head.scope == key.scope) { "Sync account mismatch" }
        val ciphertext = snapshot.ciphertext ?: return SyncDocument(VaultDocument())
        val encrypted = SyncPayload.decode(ciphertext)
        val raw = try { key.openSnapshot(encrypted, snapshot.head.version.epoch, snapshot.head.version.revision) }
            finally { encrypted.fill(0) }
        return try { SyncDocumentCodec.decode(raw) } finally { raw.fill(0) }
    }
}
