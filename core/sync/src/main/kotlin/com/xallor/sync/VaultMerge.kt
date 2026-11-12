package com.xallor.sync

import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.vault.*
import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class MergeSide { LOCAL, REMOTE }
enum class MergeChoice { LOCAL, REMOTE, BOTH }
enum class MergeKind { TOKEN, GROUP, EXTENSION }
data class MergeKey(val kind: MergeKind, val id: String)
data class MergeConflict(val key: MergeKey, val allowsBoth: Boolean)
enum class CollisionKind { CREDENTIAL, GROUP_NAME }
data class MergeCollision(val kind: CollisionKind, val ids: Set<String>)
/** Null means deliberately retain all; otherwise retain one and remap/tombstone the others. */
data class CollisionChoice(val keepId: String? = null)
class MergeInputException : IllegalArgumentException("Inconsistent sync history")

private data class Selected<T>(val value: T, val side: MergeSide)
private class Row<T>(val key: MergeKey, val local: T?, val remote: T?, val choice: MergeChoice,
    val conflict: Boolean, val allowsBoth: Boolean) {
    fun select(choices: Map<MergeKey, MergeChoice>): List<Selected<T>> {
        val selected = if (conflict) choices.getValue(key) else choice
        require(selected != MergeChoice.BOTH || allowsBoth) { "Invalid merge choice" }
        return buildList {
            if (selected != MergeChoice.REMOTE) local?.let { add(Selected(it, MergeSide.LOCAL)) }
            if (selected != MergeChoice.LOCAL) remote?.let { add(Selected(it, MergeSide.REMOTE)) }
        }
    }
}

/**
 * Plan owns copies of all three sources. No provisional document can be encoded/uploaded.
 * The caller persists planId, time and sources with its journal when a conflict needs UI input.
 */
class VaultMergePlan private constructor(private val base: SyncDocument, private val local: SyncDocument,
    private val remote: SyncDocument, val planId: String, private val timeMillis: Long) : Closeable {
    private var closed = false
    private val deadTokens = (base.vault.deletions + local.vault.deletions + remote.vault.deletions)
        .groupBy { it.tokenId }.mapValues { (_, values) ->
            values.minWith(compareBy<TokenDeletion> { it.operationId }.thenBy { it.deletedAtMillis })
        }
    private val deadGroups = base.deletedGroups + local.deletedGroups + remote.deletedGroups
    private val tokens = rows(MergeKind.TOKEN, base.vault.entries.associateBy { it.id },
        local.vault.entries.associateBy { it.id }, remote.vault.entries.associateBy { it.id },
        base.vault.deletions.map { it.tokenId }.toSet(), deadTokens.keys, ::sameToken)
    private val groups = rows(MergeKind.GROUP, base.vault.groups.associateBy { it.id },
        local.vault.groups.associateBy { it.id }, remote.vault.groups.associateBy { it.id },
        base.deletedGroups, deadGroups) { a, b -> a == b }
    private val extensions = rows(MergeKind.EXTENSION, base.vault.extensions, local.vault.extensions,
        remote.vault.extensions, emptySet(), emptySet()) { a, b -> a == b }.map { row ->
            if(row.conflict && ProfileMetadata.entryId(row.key.id)!=null)
                ProfileMetadata.automatic(base.vault.extensions[row.key.id],row.local,row.remote)?.let {
                    Row(row.key,it.value,null,MergeChoice.LOCAL,false,false)
                } ?: row
            else row
        }
    val conflicts: List<MergeConflict> = (tokens + groups + extensions).filter { it.conflict }
        .map { MergeConflict(it.key, it.allowsBoth) }

    fun copySide(side: MergeSide): SyncDocument {
        check(!closed)
        return (if (side == MergeSide.LOCAL) local else remote).copyOwned()
    }

    fun resolve(choices: Map<MergeKey, MergeChoice> = emptyMap()): MergeCandidates {
        check(!closed)
        require(choices.keys == conflicts.map { it.key }.toSet()) { "Resolve exactly the reported conflicts" }
        val groupMapping = mutableMapOf<Pair<MergeSide, String>, String>()
        val selectedGroups = groups.flatMap { row ->
            val selected = row.select(choices)
            selected.mapIndexed { index, item ->
                val id = if (item.value.id in deadGroups || index > 0) derivedId("group", item.value.id, item.side.name)
                    else item.value.id
                if (selected.size == 1) MergeSide.entries.forEach { groupMapping[it to item.value.id] = id }
                else groupMapping[item.side to item.value.id] = id
                item.value.copy(id = id)
            }
        }
        val owned = mutableListOf<TokenEntry>()
        val remappedProfiles = mutableMapOf<String,JsonElement>()
        try {
            tokens.forEach { row ->
                row.select(choices).forEachIndexed { index, item ->
                    val id = if (item.value.id in deadTokens || index > 0) derivedId("token", item.value.id, item.side.name)
                        else item.value.id
                    owned += copyToken(item.value, id, item.value.groupId?.let { groupMapping[item.side to it] })
                    if(id!=item.value.id) {
                        val source=if(item.side==MergeSide.LOCAL) local.vault else remote.vault
                        source.extensions[ProfileMetadata.key(item.value.id)]?.let { remappedProfiles[ProfileMetadata.key(id)]=it }
                    }
                }
            }
            val extra = JsonObject(extensions.mapNotNull { row ->
                row.select(choices).singleOrNull()?.value?.let { row.key.id to it }
            }.toMap()+remappedProfiles)
            val document = VaultDocument(owned.sortedBy { it.id }, selectedGroups.sortedWith(compareBy<TokenGroup> { it.order }.thenBy { it.id }),
                ProfileMetadata.keep(extra,owned.map { it.id }.toSet()), deadTokens.values.sortedBy { it.tokenId })
            val collisions = findCollisions(document, listOf(base.vault, local.vault, remote.vault))
            return MergeCandidates(document, deadGroups, collisions, planId, timeMillis)
        } catch (e: Exception) { owned.forEach { it.close() }; throw e }
    }

    private fun derivedId(kind: String, id: String, side: String) = stableId(planId, "$kind:$id:$side")
    override fun close() { closed = true; base.close(); local.close(); remote.close() }
    override fun toString() = "VaultMergePlan([REDACTED])"

    companion object {
        fun create(base: SyncDocument, local: SyncDocument, remote: SyncDocument,
            timeMillis: Long, planId: String = UUID.randomUUID().toString()): VaultMergePlan {
            UUID.fromString(planId)
            require(timeMillis >= 0)
            requireHistory(base, local); requireHistory(base, remote)
            // A deletion operation must never identify different tokens, even across snapshots.
            if ((base.vault.deletions + local.vault.deletions + remote.vault.deletions)
                    .groupBy { it.operationId }.values.any { list -> list.map { it.tokenId }.distinct().size != 1 }) throw MergeInputException()
            val owned = mutableListOf<SyncDocument>()
            try {
                listOf(base, local, remote).forEach { owned += it.copyOwned() }
                return VaultMergePlan(owned[0], owned[1], owned[2], planId, timeMillis)
            } catch (e: Exception) { owned.forEach { it.close() }; throw e }
        }

    }
}

internal fun requireHistory(base: SyncDocument, branch: SyncDocument) {
    val tokenIds = branch.vault.entries.map { it.id }.toSet() + branch.vault.deletions.map { it.tokenId }
    val groupIds = branch.vault.groups.map { it.id }.toSet() + branch.deletedGroups
    if (base.vault.entries.any { it.id !in tokenIds } || base.vault.groups.any { it.id !in groupIds }) throw MergeInputException()
    // Finalized tombstones are monotonic, not replaceable by an older/local backup.
    val deleted = branch.vault.deletions.map { it.tokenId }.toSet()
    if (base.vault.deletions.any { it.tokenId !in deleted } || !branch.deletedGroups.containsAll(base.deletedGroups)) throw MergeInputException()
}

/** Second explicit step handles new cross-device duplicate credentials and group names. */
class MergeCandidates internal constructor(private val document: VaultDocument, private val deletedGroups: Set<String>,
    val collisions: List<MergeCollision>, private val planId: String, private val timeMillis: Long) : Closeable {
    private var closed = false
    /** Display only. This type deliberately does not implement the SyncDocument wire contract. */
    fun copyForDisplay(): VaultDocument { check(!closed); return document.copyOwned() }

    fun finish(choices: Map<MergeCollision, CollisionChoice> = emptyMap()): SyncDocument {
        check(!closed)
        require(choices.keys == collisions.toSet()) { "Resolve exactly the reported collisions" }
        choices.forEach { (collision, choice) -> require(choice.keepId == null || choice.keepId in collision.ids) { "Invalid survivor" } }
        val removedTokens = mutableSetOf<String>()
        val removedGroups = mutableSetOf<String>()
        val mapping = mutableMapOf<String, String>()
        choices.forEach { (collision, choice) -> choice.keepId?.let { keep ->
            val removed = collision.ids - keep
            if (collision.kind == CollisionKind.CREDENTIAL) removedTokens += removed
            else { removedGroups += removed; removed.forEach { mapping[it] = keep } }
        } }
        val owned = mutableListOf<TokenEntry>()
        try {
            document.entries.filterNot { it.id in removedTokens }.forEach {
                owned += copyToken(it, it.id, mapping[it.groupId] ?: it.groupId)
            }
            val deletions = document.deletions + removedTokens.sorted().map {
                TokenDeletion(it, stableId(planId, "deduplicate:$it"), timeMillis)
            }
            val vault = VaultDocument(owned.sortedBy { it.id }, document.groups.filterNot { it.id in removedGroups },
                ProfileMetadata.keep(document.extensions,owned.map { it.id }.toSet()), deletions.sortedBy { it.tokenId })
            return SyncDocument(vault, deletedGroups + removedGroups)
        } catch (e: Exception) { owned.forEach { it.close() }; throw e }
    }
    override fun close() { closed = true; document.close() }
    override fun toString() = "MergeCandidates([REDACTED])"
}

private fun <T> rows(kind: MergeKind, base: Map<String, T>, local: Map<String, T>, remote: Map<String, T>,
    baseDeleted: Set<String>, deleted: Set<String>, same: (T?, T?) -> Boolean): List<Row<T>> =
    (base.keys + local.keys + remote.keys).sorted().map { id ->
        val b = base[id]; val l = local[id]; val r = remote[id]
        val key = MergeKey(kind, id)
        if (id in deleted) {
            // An unchanged stale copy cannot resurrect a deletion. A concurrent edit needs an explicit choice;
            // retaining it uses a fresh ID and leaves the original tombstone intact.
            val changed = id !in baseDeleted && ((l != null && !same(l, b)) || (r != null && !same(r, b)))
            if (changed) Row(key, l, r, MergeChoice.LOCAL, true, false)
            else Row(key, null, null, MergeChoice.LOCAL, false, false)
        } else when {
            same(l, r) -> Row(key, l, r, MergeChoice.LOCAL, false, false)
            same(l, b) -> Row(key, l, r, MergeChoice.REMOTE, false, false)
            same(r, b) -> Row(key, l, r, MergeChoice.LOCAL, false, false)
            else -> Row(key, l, r, MergeChoice.LOCAL, true, kind != MergeKind.EXTENSION && l != null && r != null)
        }
    }

internal fun sameToken(a: TokenEntry?, b: TokenEntry?): Boolean {
    if (a == null || b == null) return a == b
    return a.id == b.id && a.issuer == b.issuer && a.accountLabel == b.accountLabel &&
        a.accountAlias == b.accountAlias && a.groupId == b.groupId && a.iconId == b.iconId && a.parameters == b.parameters &&
        a.secret.useBytes { left -> b.secret.useBytes { right -> MessageDigest.isEqual(left, right) } }
}

private fun copyToken(token: TokenEntry, id: String, group: String?): TokenEntry = token.secret.useBytes { raw ->
    val secret = SecretBytes(raw)
    try { TokenEntry(token.issuer, token.accountLabel, secret, token.parameters, id, token.accountAlias, group, token.iconId) }
    catch (e: Exception) { secret.close(); throw e }
}

private fun stableId(plan: String, value: String): String = UUID.nameUUIDFromBytes("$plan:$value".toByteArray(Charsets.UTF_8)).toString()

private fun findCollisions(document: VaultDocument, sources: List<VaultDocument>): List<MergeCollision> {
    // Ephemeral keyed indexes avoid quadratic seed comparisons and never persist a guessable seed hash.
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val mac = Mac.getInstance("HmacSHA256")
    try { mac.init(SecretKeySpec(key, "HmacSHA256")) } finally { key.fill(0) }
    fun credential(token: TokenEntry): String {
        mac.update("${token.parameters.algorithm}:${token.parameters.digits}:${token.parameters.periodSeconds}:".toByteArray(Charsets.UTF_8))
        val digest = token.secret.useBytes { mac.doFinal(it) }
        return try { Base64.getEncoder().encodeToString(digest) } finally { digest.fill(0) }
    }
    fun tokens(vault: VaultDocument) = vault.entries.groupBy(::credential).mapValues { (_, tokens) -> tokens.map { it.id }.toSet() }
    fun groups(vault: VaultDocument) = vault.groups.groupBy { it.name.trim().lowercase(Locale.ROOT) }
        .mapValues { (_, groups) -> groups.map { it.id }.toSet() }
    fun collisions(kind: CollisionKind, result: Map<String, Set<String>>, known: List<Map<String, Set<String>>>) =
        result.filter { (key, ids) -> ids.size > 1 && known.none { it[key]?.containsAll(ids) == true } }
            .values.map { MergeCollision(kind, it.toSortedSet()) }
    return collisions(CollisionKind.CREDENTIAL, tokens(document), sources.map(::tokens)) +
        collisions(CollisionKind.GROUP_NAME, groups(document), sources.map(::groups))
}
