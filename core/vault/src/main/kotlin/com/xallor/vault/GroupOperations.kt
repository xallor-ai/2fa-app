package com.xallor.vault

import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.model.validLabel
import java.util.Locale

enum class GroupError { INVALID_NAME, RESERVED_NAME, DUPLICATE_NAME, LIMIT_REACHED, NOT_FOUND }
class GroupOperationException(val reason: GroupError) : IllegalArgumentException("Invalid group operation: $reason")

/** Borrow the input document; return an independent document owned by the caller. */
object GroupOperations {
    fun nameError(groups: List<TokenGroup>, name: String, excludingId: String? = null): GroupError? {
        val trimmed = name.trim()
        if (!validLabel(trimmed) || trimmed.length > 12) return GroupError.INVALID_NAME
        if (trimmed in setOf("全部", "未分组")) return GroupError.RESERVED_NAME
        if (groups.any { it.id != excludingId && it.name.trim().lowercase(Locale.ROOT) == trimmed.lowercase(Locale.ROOT) }) return GroupError.DUPLICATE_NAME
        return null
    }

    fun save(document: VaultDocument, id: String?, name: String): VaultDocument {
        if (id != null && document.groups.none { it.id == id }) throw GroupOperationException(GroupError.NOT_FOUND)
        nameError(document.groups, name, id)?.let { throw GroupOperationException(it) }
        if (id == null && document.groups.size >= 100) throw GroupOperationException(GroupError.LIMIT_REACHED)
        val groups = if (id == null) document.groups + TokenGroup(name = name.trim(), order = document.groups.size)
            else document.groups.map { if (it.id == id) it.copy(name = name.trim()) else it }
        return rebuild(document, groups)
    }

    fun delete(document: VaultDocument, id: String): VaultDocument {
        if (document.groups.none { it.id == id }) throw GroupOperationException(GroupError.NOT_FOUND)
        return rebuild(document, document.groups.filterNot { it.id == id }) { token -> token.groupId?.takeUnless { it == id } }
    }

    private fun rebuild(document: VaultDocument, groups: List<TokenGroup>, group: (TokenEntry) -> String? = { it.groupId }): VaultDocument {
        val copies = mutableListOf<TokenEntry>()
        try {
            document.entries.forEach { token ->
                token.secret.useBytes { bytes ->
                    val secret = SecretBytes(bytes)
                    try { copies += TokenEntry(token.issuer, token.accountLabel, secret, token.parameters, token.id,
                        token.accountAlias, group(token), token.iconId) }
                    catch (error: Exception) { secret.close(); throw error }
                }
            }
            return document.copyOwned(entries = copies, groups = groups)
        } finally { copies.forEach { it.close() } }
    }
}
