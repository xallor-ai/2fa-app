package com.xallor.backup

import com.xallor.crypto.Envelope
import com.xallor.importer.DuplicateDetector
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.vault.*
import java.io.Closeable
import java.util.UUID
import kotlinx.serialization.json.JsonObject

/** Prepared result is not committed until the user explicitly confirms preview. */
class RestorePreview(val document: VaultDocument, val added: Int, val duplicates: Int, val remappedGroups: Int) : Closeable {
    override fun close() = document.close()
}

object BackupService {
    private const val CONTEXT = "xallor:backup:v1"

    fun export(document: VaultDocument, password: CharArray): ByteArray {
        // A portable backup contains only visible credentials, never deleted-secret undo snapshots.
        val encoded = document.copyOwned(deletions = emptyList(), pendingUndo = null,
            extensions = ProfileMetadata.keep(document.extensions,document.entries.map { it.id }.toSet())).use(VaultCodec::encode)
        return try { Envelope.sealWithPassword(encoded, password, CONTEXT) } finally { encoded.fill(0) }
    }

    fun decrypt(bytes: ByteArray, password: CharArray): VaultDocument {
        val decoded = Envelope.openWithPassword(bytes, password, CONTEXT)
        return try { VaultCodec.decode(decoded) } finally { decoded.fill(0) }
    }

    /** Neither source is mutated; result owns copies. Conflicting IDs keep both credentials. */
    fun preview(current: VaultDocument, incoming: VaultDocument, selectedIds: Set<String>): RestorePreview {
        require(selectedIds.all { id -> incoming.entries.any { it.id == id } }) { "Invalid restore selection" }
        val result = mutableListOf<TokenEntry>()
        try {
            current.entries.forEach { result += copy(it, it.id, it.groupId) }
            val groups = current.groups.toMutableList()
            val mapping = mutableMapOf<String, String>()
            var remapped = 0
            val usedGroups = incoming.entries.filter { it.id in selectedIds }.mapNotNull { it.groupId }.toSet()
            incoming.groups.filter { it.id in usedGroups }.forEach { group ->
                val sameId = groups.find { it.id == group.id }
                when {
                    sameId != null && sameId.name == group.name -> mapping[group.id] = sameId.id
                    sameId != null -> {
                        val new = group.copy(id = UUID.randomUUID().toString())
                        groups += new; mapping[group.id] = new.id; remapped++
                    }
                    else -> {
                        val sameName = groups.find { it.name == group.name }
                        if (sameName != null) { mapping[group.id] = sameName.id; remapped++ }
                        else { groups += group; mapping[group.id] = group.id }
                    }
                }
            }
            var added = 0
            var duplicates = 0
            val tokenMapping = mutableMapOf<String,String>()
            incoming.entries.filter { it.id in selectedIds }.forEach { token ->
                if (result.any { DuplicateDetector.sameCredential(it, token) }) duplicates++
                else {
                    val id = if (result.any { it.id == token.id } || current.deletions.any { it.tokenId == token.id }) UUID.randomUUID().toString() else token.id
                    tokenMapping[token.id]=id
                    result += copy(token, id, token.groupId?.let(mapping::getValue)); added++
                }
            }
            // Unknown extension keys from the current vault win on collision; do not execute them.
            val extensions = ProfileMetadata.restored(current.extensions,incoming.extensions,tokenMapping)
            return RestorePreview(current.copyOwned(entries = result, groups = groups, extensions = extensions), added, duplicates, remapped)
        } finally { result.forEach { it.close() } }
    }

    private fun copy(token: TokenEntry, id: String, group: String?): TokenEntry = token.secret.useBytes { bytes ->
        TokenEntry(token.issuer, token.accountLabel, SecretBytes(bytes), token.parameters, id,
            token.accountAlias, group, token.iconId)
    }
}
