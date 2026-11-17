package com.xallor.sync

import com.xallor.protocol.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class JournalFormatException : IllegalArgumentException("Invalid encrypted sync journal")
class StaleSyncWorkException : IllegalStateException("Sync work is no longer current")
class LocalRevisionException : IllegalStateException("Local vault changed during sync")
class UnmergedLocalChangesException : IllegalStateException("Local changes must be merged before accepting a download")
enum class SyncObservation { CURRENT, RESET_REQUIRED }

/** A lease is a cancellation generation, not an authentication credential. */
data class SyncLease(val scope: AccountScope, val taskId: String)
class JournalStatus internal constructor(val localRevision: Long, val scope: AccountScope?, val enabled: Boolean,
    val baseline: SyncVersion?, val observed: SyncVersion?, val resetTarget: SyncVersion?, val pendingOperation: String?,
    val caughtUp: Boolean, val reviewId: String? = null) {
    override fun toString() = "JournalStatus([REDACTED])"
}

@Serializable internal enum class BlobKind { LOCAL, SNAPSHOT, UPLOAD, CHOICES }
@Serializable internal data class BlobRef(val id: String, val digest: String, val kind: BlobKind) {
    init { canonicalId(id); require(digest.matches(Regex("[0-9a-f]{64}"))) }
}
@Serializable internal data class BaselineRef(val version: SyncVersion, val document: BlobRef) {
    init { require(document.kind == BlobKind.SNAPSHOT) }
}
@Serializable internal data class QueuedRef(val expected: SyncVersion, val operationId: String,
    val document: BlobRef, val ciphertext: BlobRef, val localRevision: Long) {
    init {
        canonicalId(operationId)
        require(expected.revision < MAX_JSON_SAFE_INTEGER && document.kind == BlobKind.SNAPSHOT && ciphertext.kind == BlobKind.UPLOAD && localRevision > 0)
    }
}
@Serializable internal data class ReviewRef(val id: String, val revision: Long, val localRevision: Long,
    val downloaded: SyncVersion, val timeMillis: Long, val base: BlobRef, val branch: BlobRef, val remote: BlobRef,
    val choices: BlobRef, val pendingOperation: String? = null, val approved: Boolean = false) {
    init {
        canonicalId(id); pendingOperation?.let(::canonicalId)
        require(revision >= 0 && localRevision >= 0 && timeMillis >= 0)
        require(listOf(base, branch, remote).all { it.kind == BlobKind.SNAPSHOT } && choices.kind == BlobKind.CHOICES)
    }
    fun refs() = listOf(base, branch, remote, choices)
}
@Serializable internal data class Binding(val scope: AccountScope, val enabled: Boolean, val taskId: String,
    val baseline: BaselineRef? = null, val observed: SyncVersion? = null, val pending: QueuedRef? = null,
    val resetTarget: SyncVersion? = null, val baselineLocalRevision: Long? = null, val review: ReviewRef? = null) {
    init {
        canonicalId(taskId)
        require(baseline == null || (observed != null && sameEra(baseline.version, observed) && baseline.version.revision <= observed.revision))
        require(pending == null || (baseline != null && pending.expected == baseline.version))
        require(baselineLocalRevision == null || (baseline != null && baselineLocalRevision >= 0))
        require(review == null || (review.downloaded == observed && review.pendingOperation == pending?.operationId && resetTarget == null))
    }
}
@Serializable internal data class JournalRecord(val version: Int = 1, val localRevision: Long,
    val local: BlobRef, val binding: Binding? = null) {
    init {
        require(version == 1 && localRevision >= 0 && local.kind == BlobKind.LOCAL)
        require((binding?.baselineLocalRevision ?: 0) <= localRevision && (binding?.pending?.localRevision ?: 0) <= localRevision)
        require(binding?.review == null || binding.review.localRevision == localRevision)
    }
    fun refs(): List<BlobRef> = listOfNotNull(local, binding?.baseline?.document, binding?.pending?.document, binding?.pending?.ciphertext) + binding?.review?.refs().orEmpty()
    fun status() = JournalStatus(localRevision, binding?.scope, binding?.enabled ?: false,
        binding?.baseline?.version, binding?.observed, binding?.resetTarget, binding?.pending?.operationId,
        binding != null && binding.enabled && binding.resetTarget == null && binding.pending == null &&
            binding.review == null && binding.baseline != null && binding.baseline.version == binding.observed && binding.baselineLocalRevision == localRevision,
        binding?.review?.id)
}

internal fun canonicalId(id: String) { require(UUID.fromString(id).toString() == id) { "Invalid identity" } }
internal fun sameEra(a: SyncVersion, b: SyncVersion) = a.generation == b.generation && a.epoch == b.epoch
internal fun nextRevision(version: Long): Long { check(version < Long.MAX_VALUE) { "Local revision exhausted" }; return version + 1 }

internal object JournalCodec {
    private val json = Json { ignoreUnknownKeys = false; isLenient = false }
    private const val LIMIT = 16384
    fun encode(record: JournalRecord): ByteArray = json.encodeToString(record).toByteArray(Charsets.UTF_8).also {
        if (it.size > LIMIT) { it.fill(0); throw JournalFormatException() }
    }
    fun decode(raw: ByteArray): JournalRecord = try {
        require(raw.size <= LIMIT)
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
        json.decodeFromString<JournalRecord>(text)
    } catch (_: Exception) { throw JournalFormatException() }
}
