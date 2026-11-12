package com.xallor.sync

import com.xallor.model.*
import com.xallor.vault.TokenDeletion
import com.xallor.vault.ProfileMetadata
import java.util.UUID

/** Metadata-only cloud editing preserves original account label, credential parameters and unknown extensions. */
object CloudEdits {
    fun edit(source: SyncDocument,id: String,issuer: String,alias: String?,groupId: String?,iconId: String?): SyncDocument {
        require(validLabel(issuer,allowEmpty=true) && (alias==null || validLabel(alias,allowEmpty=true)))
        require(iconId==null || validLabel(iconId))
        val original=requireNotNull(source.vault.entries.find { it.id==id }) { "Cloud token no longer exists" }
        return original.secret.useBytes { secret ->
            TokenEntry(issuer,original.accountLabel,SecretBytes(secret),original.parameters,original.id,alias,groupId,iconId).use { next ->
                SyncDocument(source.vault.copyOwned(entries=source.vault.entries.map { if(it.id==id) next else it }),source.deletedGroups)
            }
        }
    }
    fun delete(source: SyncDocument,id: String,nowMillis: Long): SyncDocument {
        require(source.vault.entries.any { it.id==id }) { "Cloud token no longer exists" }
        val deletion=TokenDeletion(id,UUID.randomUUID().toString(),nowMillis)
        return SyncDocument(source.vault.copyOwned(entries=source.vault.entries.filterNot { it.id==id },deletions=source.vault.deletions+deletion,
            extensions=ProfileMetadata.keep(source.vault.extensions,source.vault.entries.filterNot { it.id==id }.map { it.id }.toSet())),source.deletedGroups)
    }
}
