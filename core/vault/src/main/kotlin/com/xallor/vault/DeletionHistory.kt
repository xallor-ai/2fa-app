package com.xallor.vault

import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import java.io.Closeable
import java.util.UUID
import java.security.MessageDigest

data class VaultTime(val wallMillis: Long, val elapsedMillis: Long, val bootId: String) {
    init { require(wallMillis >= 0 && elapsedMillis >= 0 && bootId.isNotBlank() && bootId.length <= 128) }
}

data class TokenDeletion(val tokenId: String, val operationId: String, val deletedAtMillis: Long) {
    init { UUID.fromString(tokenId); UUID.fromString(operationId); require(deletedAtMillis >= 0) }
}

/** Local-only encrypted snapshot; never export or upload this object. */
class PendingUndo(val token: TokenEntry, val operationId: String, val startedElapsedMillis: Long, val bootId: String) : Closeable {
    init {
        UUID.fromString(operationId)
        require(startedElapsedMillis >= 0 && bootId.isNotBlank() && bootId.length <= 128)
    }
    fun remainingMillis(time: VaultTime): Long {
        if (bootId != time.bootId || time.elapsedMillis < startedElapsedMillis) return 0
        return (10000L - (time.elapsedMillis - startedElapsedMillis)).coerceAtLeast(0)
    }
    override fun close() = token.close()
    override fun toString() = "PendingUndo([REDACTED])"
}

internal fun TokenEntry.ownedCopy(group: String? = groupId): TokenEntry = secret.useBytes { bytes ->
    val copied = SecretBytes(bytes)
    try { TokenEntry(issuer, accountLabel, copied, parameters, id, accountAlias, group, iconId) }
    catch (error: Exception) { copied.close(); throw error }
}

object DeletionHistory {
    fun delete(document: VaultDocument, id: String, time: VaultTime): VaultDocument {
        val token = requireNotNull(document.entries.find { it.id == id }) { "Token not found" }
        val deletion = TokenDeletion(id, UUID.randomUUID().toString(), time.wallMillis)
        val pending = PendingUndo(token, deletion.operationId, time.elapsedMillis, time.bootId)
        // copyOwned borrows pending; its token still belongs to the caller's document.
        return document.copyOwned(entries = document.entries.filterNot { it.id == id },
            deletions = document.deletions + deletion, pendingUndo = pending,
            extensions = ProfileMetadata.keep(document.extensions,document.entries.map { it.id }.toSet()))
    }

    fun undo(document: VaultDocument, operationId: String, time: VaultTime): VaultDocument {
        val pending = document.pendingUndo
        if (pending == null || pending.operationId != operationId || pending.remainingMillis(time) == 0L) {
            return expire(document, time)
        }
        // An explicit import/add may already have restored the credential under a new identity.
        if (document.entries.any { entry -> entry.parameters == pending.token.parameters &&
            entry.secret.useBytes { left -> pending.token.secret.useBytes { right -> MessageDigest.isEqual(left, right) } } }) {
            return document.copyOwned(pendingUndo = null,extensions=ProfileMetadata.keep(document.extensions,document.entries.map { it.id }.toSet()))
        }
        val group = pending.token.groupId?.takeIf { id -> document.groups.any { it.id == id } }
        pending.token.ownedCopy(group).use { restored ->
            return document.copyOwned(entries = document.entries + restored,
                deletions = document.deletions.filterNot { it.operationId == operationId }, pendingUndo = null)
        }
    }

    fun expire(document: VaultDocument, time: VaultTime): VaultDocument {
        val pending=document.pendingUndo?.takeIf { it.remainingMillis(time)>0 }
        return document.copyOwned(pendingUndo=pending,extensions=ProfileMetadata.keep(document.extensions,
            document.entries.map { it.id }.toSet()+listOfNotNull(pending?.token?.id)))
    }

    /** Future sync must use only finalized tombstones, never the local undo snapshot. */
    fun readyDeletions(document: VaultDocument, time: VaultTime): List<TokenDeletion> {
        val held = document.pendingUndo?.takeIf { it.remainingMillis(time) > 0 }?.operationId
        return document.deletions.filterNot { it.operationId == held }
    }
}
