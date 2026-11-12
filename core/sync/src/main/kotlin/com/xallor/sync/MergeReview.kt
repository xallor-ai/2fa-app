package com.xallor.sync

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class StaleMergeReviewException : IllegalStateException("Merge review changed; reload before choosing")

/** Owned, immutable snapshot for UI. Saving and committing require both id and revision. */
class MergeReview internal constructor(val id: String, val revision: Long, val approved: Boolean, private val plan: VaultMergePlan,
    choices: Map<MergeKey, MergeChoice>, collisionChoices: Map<MergeCollision, CollisionChoice>) : Closeable {
    val choices = choices.toMap()
    val collisionChoices = collisionChoices.mapKeys { it.key.copy(ids = it.key.ids.toSet()) }.toMap()
    val conflicts: List<MergeConflict> get() = plan.conflicts.toList()
    val collisions: List<MergeCollision> get() = if (choices.keys == plan.conflicts.map { it.key }.toSet())
        plan.resolve(choices).use { it.collisions.toList() } else emptyList()
    val ready: Boolean get() = choices.keys == plan.conflicts.map { it.key }.toSet() && collisionChoices.keys == collisions.toSet()
    init { validate(choices, collisionChoices) }
    fun copySide(side: MergeSide): SyncDocument = plan.copySide(side)
    fun copyCandidates(): com.xallor.vault.VaultDocument {
        require(choices.keys == plan.conflicts.map { it.key }.toSet()) { "Resolve fields before preview" }
        return plan.resolve(choices).use { it.copyForDisplay() }
    }
    internal fun validate(selected: Map<MergeKey, MergeChoice>, duplicates: Map<MergeCollision, CollisionChoice>) {
        val allowed = plan.conflicts.associateBy { it.key }
        require(selected.keys.all { it in allowed }) { "Unknown merge choice" }
        require(selected.all { (key, choice) -> choice != MergeChoice.BOTH || allowed.getValue(key).allowsBoth }) { "Invalid merge choice" }
        if (selected.keys != allowed.keys) require(duplicates.isEmpty()) { "Resolve fields before duplicates" }
        else plan.resolve(selected).use { candidates ->
            require(duplicates.keys.all { it in candidates.collisions }) { "Unknown duplicate choice" }
            require(duplicates.all { (collision, choice) -> choice.keepId == null || choice.keepId in collision.ids }) { "Invalid duplicate choice" }
        }
    }
    internal fun finish(): SyncDocument {
        check(ready) { "Merge review is incomplete" }
        return plan.resolve(choices).use { it.finish(collisionChoices) }
    }
    override fun close() = plan.close()
    override fun toString() = "MergeReview([REDACTED])"
}

/** Lists avoid JSON object keys containing private extension names or structured collision keys. */
internal object MergeChoicesCodec {
    private const val LIMIT = 8 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = false; isLenient = false }
    @Serializable private data class Field(val kind: String, val id: String, val choice: String)
    @Serializable private data class Duplicate(val kind: String, val ids: List<String>, val keep: String? = null)
    @Serializable private data class Stored(val version: Int = 1, val fields: List<Field>, val duplicates: List<Duplicate>)
    fun encode(fields: Map<MergeKey, MergeChoice>, duplicates: Map<MergeCollision, CollisionChoice>): ByteArray {
        require(duplicates.size <= 20000)
        return json.encodeToString(Stored(fields = fields.map { (k, v) -> Field(k.kind.name, k.id, v.name) },
            duplicates = duplicates.map { (k, v) -> Duplicate(k.kind.name, k.ids.sorted(), v.keepId) })).toByteArray(Charsets.UTF_8).also {
            if (it.size > LIMIT) { it.fill(0); throw JournalFormatException() }
        }
    }
    fun decode(bytes: ByteArray): Pair<Map<MergeKey, MergeChoice>, Map<MergeCollision, CollisionChoice>> = try {
        require(bytes.size <= LIMIT)
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val stored = json.decodeFromString<Stored>(text)
        require(stored.version == 1 && stored.duplicates.size <= 20000)
        val fields = stored.fields.associate { MergeKey(MergeKind.valueOf(it.kind), it.id) to MergeChoice.valueOf(it.choice) }
        val duplicates = stored.duplicates.associate {
            require(it.ids.size in 2..10000 && it.ids.distinct().size == it.ids.size)
            it.ids.forEach(::canonicalId)
            require(it.keep == null || it.keep in it.ids)
            MergeCollision(CollisionKind.valueOf(it.kind), it.ids.toSet()) to CollisionChoice(it.keep)
        }
        require(fields.size == stored.fields.size && duplicates.size == stored.duplicates.size)
        fields to duplicates
    } catch (_: Exception) { throw JournalFormatException() }
}
