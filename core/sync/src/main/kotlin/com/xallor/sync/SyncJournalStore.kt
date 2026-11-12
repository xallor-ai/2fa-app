package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.crypto.Envelope
import com.xallor.model.SecretBytes
import com.xallor.protocol.*
import com.xallor.vault.*
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.UUID

/**
 * Immutable ciphertext objects, one encrypted atomic manifest. A commit publishes local vault,
 * baseline and pending operation together. Orphan objects are safe to collect under its file lock.
 * Does not own or invoke HTTP. Callers must send only a persisted pending request.
 */
class SyncJournalStore(directory: Path, key: ByteArray, beforeCommit: () -> Unit = {}) : Closeable {
    private val folder = directory.toAbsolutePath().normalize()
    private val objects = folder.resolve("objects")
    private val deviceKey = SecretBytes(key)
    private val manifest = EncryptedFileStore(folder.resolve("state.bin"), key, CONTEXT, beforeAtomicReplace = beforeCommit)
    init { require(key.size == 32); Files.createDirectories(objects) }

    /** Explicit initialization/migration only. Existing valid state always wins; corruption never resets. */
    fun initialize(initial: VaultDocument) {
        initialize { initial.copyOwned() }
    }
    /** Supplier runs only for the first commit, under the manifest lock; returned document is owned here. */
    fun initialize(loadInitial: () -> VaultDocument) {
        var created: BlobRef? = null
        try {
            manifest.update { raw ->
                if (raw != null) JournalCodec.encode(JournalCodec.decode(raw))
                else {
                    // An absent manifest is not evidence of a fresh vault. A partial
                    // restore/loss can leave the only remaining ciphertext here.
                    // Never initialize over it and later collect it as an orphan.
                    Files.newDirectoryStream(objects).use { stream ->
                        if (stream.iterator().hasNext()) throw JournalFormatException()
                    }
                    loadInitial().use { initial ->
                        val local = saveLocal(initial).also { created = it }
                        JournalCodec.encode(JournalRecord(localRevision = 0, local = local))
                    }
                }
            }
        } catch (failure: Throwable) {
            // A known failed first commit may clean only its own newly staged blob,
            // and only after rechecking absence under the same cross-process lock.
            // A killed/closed process or unreadable state keeps the blob and fails
            // closed on reopen; it must not be guessed to be a new installation.
            created?.let { ref -> runCatching {
                manifest.inspect { raw -> if (raw == null) Files.deleteIfExists(path(ref.id)) }
            } }
            throw failure
        }
    }
    fun status(): JournalStatus = inspect { it.status() }
    fun readLocal(): VaultDocument = inspect { readLocal(it.local) }
    /** Caller owns the returned document; revision and document are read under one lock. */
    fun readLocalWithRevision(): Pair<Long, VaultDocument> = inspect { it.localRevision to readLocal(it.local) }
    /** Callback borrows the document under the manifest lock. Do not re-enter this journal or suspend. */
    fun <T> inspectLocalWithRevision(read: (Long, VaultDocument) -> T): T = inspect { state ->
        readLocal(state.local).use { read(state.localRevision, it) }
    }
    fun readBase(lease: SyncLease): SyncDocument = inspect { state ->
        val binding = requireLease(state, lease)
        binding.baseline?.let { readDocument(it.document) } ?: SyncDocument(VaultDocument())
    }
    /** Recovery validation also reads a disabled baseline, without starting sync or changing its lease. */
    internal fun inspectRestoredBaseline(head: SyncHead, enabled: Boolean, read: (SyncDocument) -> Unit) = inspect { state ->
        val binding = checkNotNull(state.binding) { "Missing recovery binding" }
        check(binding.scope == head.scope && binding.enabled == enabled && binding.observed == head.version &&
            binding.baseline?.version == head.version && binding.baselineLocalRevision == state.localRevision &&
            binding.pending == null && binding.review == null && binding.resetTarget == null) { "Recovery binding changed" }
        readDocument(checkNotNull(binding.baseline).document).use(read)
    }
    fun acquire(): SyncLease = inspect { state ->
        val binding = state.binding ?: throw StaleSyncWorkException()
        requireLease(state, SyncLease(binding.scope, binding.taskId))
        SyncLease(binding.scope, binding.taskId)
    }

    /** Local edits keep an unknown-outcome upload intact; its acknowledgement must not erase this edit. */
    fun updateLocal(change: (VaultDocument) -> VaultDocument) = transaction { state ->
        readLocal(state.local).use { old ->
            change(old).use { next -> state.copy(localRevision = nextRevision(state.localRevision), local = saveLocal(next),
                binding = state.binding?.copy(review = null)) }
        }
    }
    /** Optional metadata workers compare under the manifest lock; rejected work writes nothing. */
    fun tryUpdateLocal(expectedRevision: Long, change: (VaultDocument) -> VaultDocument?): Boolean {
        require(expectedRevision>=0)
        return compareUpdate(expectedRevision,change)
    }
    /** Caller must validate its complete target inside this transaction; unrelated edits may coexist. */
    fun updateLocalIf(change: (VaultDocument) -> VaultDocument?): Boolean = compareUpdate(null,change)
    private fun compareUpdate(expectedRevision: Long?, change: (VaultDocument) -> VaultDocument?): Boolean {
        return try {
            transaction { state ->
                if(expectedRevision!=null && state.localRevision!=expectedRevision) throw NoLocalChange()
                readLocal(state.local).use { old ->
                    val next=change(old) ?: throw NoLocalChange()
                    next.use { state.copy(localRevision=nextRevision(state.localRevision),local=saveLocal(it),
                        binding=state.binding?.copy(review=null)) }
                }
            }
            true
        } catch (_: NoLocalChange) { false }
    }
    private class NoLocalChange : RuntimeException()
    fun bind(scope: AccountScope, enabled: Boolean = true) = transaction { state ->
        val old = state.binding?.takeIf { it.scope == scope }
        state.copy(binding = old?.copy(enabled = enabled, taskId = newId()) ?: Binding(scope, enabled, newId()))
    }
    fun unbind() = transaction { it.copy(binding = null) }
    fun setEnabled(enabled: Boolean) = transaction { state ->
        val binding = state.binding ?: throw StaleSyncWorkException()
        state.copy(binding = binding.copy(enabled = enabled, taskId = newId()))
    }

    /** A new generation, epoch, rollback or explicit server reset gates all background work. */
    fun observe(lease: SyncLease, head: SyncHead): SyncObservation {
        var outcome = SyncObservation.CURRENT
        transaction { state ->
            val binding = requireLease(state, lease)
            require(head.scope == binding.scope) { "Sync account mismatch" }
            val previous = binding.observed
            val reset = head.requiresConfirmation || (previous != null &&
                (!sameEra(previous, head.version) || head.version.revision < previous.revision))
            if (reset) {
                outcome = SyncObservation.RESET_REQUIRED
                state.copy(binding = binding.copy(resetTarget = head.version, taskId = newId(), review = null))
            } else state.copy(binding = binding.copy(observed = head.version,
                review = binding.review?.takeIf { it.downloaded == head.version }))
        }
        return outcome
    }

    /** Persist the preview gate without discarding local data, the baseline or pending requests. */
    fun holdReset(head: SyncHead) = transaction { state ->
        val binding = state.binding ?: throw StaleSyncWorkException()
        require(head.scope == binding.scope) { "Reset account mismatch" }
        state.copy(binding = binding.copy(resetTarget = head.version, taskId = newId(), review = null))
    }

    /** After explicit user confirmation AND server reauthentication/authorization, retain local data. */
    fun confirmReset(head: SyncHead) = transaction { state ->
        val binding = state.binding ?: throw StaleSyncWorkException()
        require(head.scope == binding.scope && head.enabled && !head.requiresConfirmation && head.version == binding.resetTarget) {
            "Reset confirmation does not match server state"
        }
        state.copy(binding = binding.copy(baseline = null, pending = null, observed = head.version, resetTarget = null,
            baselineLocalRevision = null, taskId = newId(), review = null))
    }

    /**
     * Atomically installs a resolved merge and persists its exact upload. Replacing an unknown-outcome
     * request requires a strictly newer downloaded revision, so its old CAS can no longer succeed.
     */
    fun stage(lease: SyncLease, localRevision: Long, downloaded: SyncHead, remote: SyncDocument,
        merged: SyncDocument, accountKey: AccountVaultKey, time: VaultTime, replacesOperation: String? = null) {
        require(accountKey.scope == lease.scope) { "Sync account mismatch" }
        transaction { state ->
            require(requireLease(state, lease).review == null) { "Commit the saved merge review explicitly" }
            stageRecord(state, lease, localRevision, downloaded, remote, merged, accountKey, time, replacesOperation)
        }
    }

    private fun stageRecord(state: JournalRecord, lease: SyncLease, localRevision: Long, downloaded: SyncHead,
        remote: SyncDocument, merged: SyncDocument, accountKey: AccountVaultKey, time: VaultTime, replacesOperation: String?): JournalRecord {
        require(accountKey.scope == lease.scope) { "Sync account mismatch" }
        val binding = requireDownloaded(state, lease, localRevision, downloaded)
        requireRemote(downloaded, remote)
        val previous = binding.pending
        require(previous?.operationId == replacesOperation) { "Pending operation mismatch" }
        require(previous == null || downloaded.version.revision > previous.expected.revision) { "Unknown upload must be retried unchanged" }
        validateMerge(state, binding, remote, merged, time)
        val prepared = SyncEncryption.prepare(merged, accountKey, downloaded.version)
        val rawCiphertext = SyncPayload.decode(prepared.ciphertext)
        val upload = try { saveBlob(rawCiphertext, BlobKind.UPLOAD) } finally { rawCiphertext.fill(0) }
        val base = BaselineRef(downloaded.version, saveDocument(remote))
        val next = nextRevision(state.localRevision)
        val pending = QueuedRef(downloaded.version, prepared.operationId, saveDocument(merged), upload, next)
        return state.copy(localRevision = next, local = saveLocal(merged.vault),
            binding = binding.copy(baseline = base, pending = pending, baselineLocalRevision = null, review = null))
    }

    /** Persist all three sources and stable plan identity. Does not change the local vault or queue. */
    fun holdReview(lease: SyncLease, localRevision: Long, downloaded: SyncHead, remote: SyncDocument, time: VaultTime): String {
        var id: String? = null
        transaction { state ->
            val binding = requireDownloaded(state, lease, localRevision, downloaded)
            requireRemote(downloaded, remote)
            require(binding.pending == null || downloaded.version.revision > binding.pending.expected.revision) { "Unknown upload must be retried unchanged" }
            if (binding.review != null) { id = binding.review.id; return@transaction state }
            readBase(binding).use { base -> readLocal(state.local).use { local ->
                SyncProjection.fromLocal(local, base, time).use { branch ->
                    val planId = newId()
                    VaultMergePlan.create(base, branch, remote, time.wallMillis, planId).use { plan ->
                        require(plan.conflicts.isNotEmpty() || plan.resolve().use { it.collisions.isNotEmpty() }) { "No merge review needed" }
                    }
                    val review = ReviewRef(planId, 0, localRevision, downloaded.version, time.wallMillis,
                        saveDocument(base), saveDocument(branch), saveDocument(remote), saveChoices(emptyMap(), emptyMap()), binding.pending?.operationId)
                    id = planId
                    state.copy(binding = binding.copy(review = review))
                }
            } }
        }
        return checkNotNull(id)
    }

    fun readReview(lease: SyncLease): MergeReview? = inspect { state -> requireLease(state, lease).review?.let(::readReview) }

    /** Partial selections are durable. Changing field choices requires compatible duplicate choices. */
    fun saveReview(lease: SyncLease, id: String, revision: Long, choices: Map<MergeKey, MergeChoice>,
        collisionChoices: Map<MergeCollision, CollisionChoice> = emptyMap()) {
        val selected = choices.toMap()
        val duplicates = collisionChoices.mapKeys { it.key.copy(ids = it.key.ids.toSet()) }.toMap()
        transaction { state ->
            val binding = requireLease(state, lease)
            val ref = requireReview(binding, id, revision)
            readReview(ref).use { it.validate(selected, duplicates) }
            state.copy(binding = binding.copy(review = ref.copy(revision = nextRevision(ref.revision), choices = saveChoices(selected, duplicates), approved = false)))
        }
    }

    /** Explicit user confirmation; selecting the last radio option alone must not upload anything. */
    fun approveReview(lease: SyncLease, id: String, revision: Long) = transaction { state ->
        val binding = requireLease(state, lease)
        val ref = requireReview(binding, id, revision)
        readReview(ref).use { check(it.ready) { "Merge review is incomplete" } }
        state.copy(binding = binding.copy(review = ref.copy(revision = nextRevision(ref.revision), approved = true)))
    }

    /** Resolves the saved selection and stages its upload in the SAME manifest transaction. */
    fun commitReview(lease: SyncLease, id: String, revision: Long, accountKey: AccountVaultKey, time: VaultTime) = transaction { state ->
        val binding = requireLease(state, lease)
        val ref = requireReview(binding, id, revision)
        check(ref.approved) { "Merge review requires confirmation" }
        readReview(ref).use { review -> review.finish().use { merged -> readDocument(ref.remote).use { remote ->
            stageRecord(state, lease, ref.localRevision, SyncHead(lease.scope, ref.downloaded, true), remote, merged,
                accountKey, time, ref.pendingOperation)
        } } }
    }

    private fun requireReview(binding: Binding, id: String, revision: Long): ReviewRef = binding.review
        ?.takeIf { it.id == id && it.revision == revision } ?: throw StaleMergeReviewException()
    private fun readBase(binding: Binding): SyncDocument = binding.baseline?.let { readDocument(it.document) } ?: SyncDocument(VaultDocument())
    private fun readReview(ref: ReviewRef): MergeReview = readDocument(ref.base).use { base ->
        readDocument(ref.branch).use { branch -> readDocument(ref.remote).use { remote ->
            val raw = readBlob(ref.choices)
            val selected = try { MergeChoicesCodec.decode(raw) } finally { raw.fill(0) }
            val plan = VaultMergePlan.create(base, branch, remote, ref.timeMillis, ref.id)
            try { MergeReview(ref.id, ref.revision, ref.approved, plan, selected.first, selected.second) }
            catch (failure: Exception) { plan.close(); throw failure }
        } }
    }
    private fun saveChoices(choices: Map<MergeKey, MergeChoice>, collisions: Map<MergeCollision, CollisionChoice>): BlobRef {
        val raw = MergeChoicesCodec.encode(choices, collisions)
        return try { saveBlob(raw, BlobKind.CHOICES) } finally { raw.fill(0) }
    }

    /** Fast path for a conflict-free merge equal to the download. Explicit resolutions use stage(). */
    fun acceptDownload(lease: SyncLease, localRevision: Long, downloaded: SyncHead, remote: SyncDocument, time: VaultTime) = transaction { state ->
        val binding = requireDownloaded(state, lease, localRevision, downloaded)
        requireRemote(downloaded, remote)
        require(binding.pending == null) { "Resolve the pending upload first" }
        require(binding.review == null) { "Commit the saved merge review explicitly" }
        validateMerge(state, binding, remote, remote, time)
        requireFastForward(state, binding, remote, time)
        state.copy(localRevision = nextRevision(state.localRevision), local = saveLocal(remote.vault),
            binding = binding.copy(baseline = BaselineRef(downloaded.version, saveDocument(remote)), baselineLocalRevision = nextRevision(state.localRevision)))
    }

    fun pending(lease: SyncLease): SyncWrite? = inspect { state ->
        val pending = requireLease(state, lease).pending ?: return@inspect null
        val bytes = readBlob(pending.ciphertext)
        try { SyncWrite(pending.expected, pending.operationId, SyncPayload.encode(bytes)) } finally { bytes.fill(0) }
    }

    /** A late receipt advances only the baseline it belongs to; never rewrites current local data. */
    fun acknowledge(lease: SyncLease, receipt: SyncReceipt) = transaction { state ->
        val binding = requireLease(state, lease)
        val pending = binding.pending ?: throw StaleSyncWorkException()
        val committed = pending.expected.copy(revision = pending.expected.revision + 1)
        require(receipt.operationId == pending.operationId && receipt.head.scope == binding.scope &&
            receipt.head.version == committed && receipt.head.enabled && !receipt.head.requiresConfirmation) { "Unexpected sync receipt" }
        val observed = binding.observed!!
        state.copy(binding = binding.copy(baseline = BaselineRef(committed, pending.document), pending = null,
            observed = if (observed.revision > committed.revision) observed else committed, baselineLocalRevision = pending.localRevision, review = null))
    }

    /** Serialized with readers and writers in every store instance/process. Never deletes referenced data. */
    fun collectOrphans(): Int = inspect { collect(it) }

    private fun validateMerge(state: JournalRecord, binding: Binding, remote: SyncDocument, merged: SyncDocument, time: VaultTime) {
        (binding.baseline?.let { readDocument(it.document) } ?: SyncDocument(VaultDocument())).use { base ->
            requireHistory(base, remote)
            requireHistory(remote, merged)
            readLocal(state.local).use { local -> SyncProjection.fromLocal(local, base, time).use { requireHistory(it, merged) } }
        }
    }
    private fun requireFastForward(state: JournalRecord, binding: Binding, remote: SyncDocument, time: VaultTime) {
        (binding.baseline?.let { readDocument(it.document) } ?: SyncDocument(VaultDocument())).use { base ->
            readLocal(state.local).use { local -> SyncProjection.fromLocal(local, base, time).use { branch ->
                VaultMergePlan.create(base, branch, remote, time.wallMillis).use { plan ->
                    if (plan.conflicts.isNotEmpty()) throw UnmergedLocalChangesException()
                    plan.resolve().use { candidates ->
                        if (candidates.collisions.isNotEmpty()) throw UnmergedLocalChangesException()
                        candidates.finish().use { merged ->
                            if (!sameDocument(merged, remote)) throw UnmergedLocalChangesException()
                        }
                    }
                }
            } }
        }
    }
    private fun requireDownloaded(state: JournalRecord, lease: SyncLease, revision: Long, head: SyncHead): Binding {
        val binding = requireLease(state, lease)
        if (revision != state.localRevision) throw LocalRevisionException()
        require(head.scope == binding.scope && head.version == binding.observed && head.enabled && !head.requiresConfirmation) { "Stale downloaded snapshot" }
        return binding
    }
    private fun requireRemote(head: SyncHead, remote: SyncDocument) {
        if (head.version.revision == 0L) require(remote.vault.entries.isEmpty() && remote.vault.groups.isEmpty() &&
            remote.vault.deletions.isEmpty() && remote.vault.extensions.isEmpty() && remote.deletedGroups.isEmpty()) { "Nonempty revision zero snapshot" }
    }
    private fun requireLease(state: JournalRecord, lease: SyncLease): Binding {
        val binding = state.binding
        if (binding == null || binding.scope != lease.scope || binding.taskId != lease.taskId || !binding.enabled || binding.resetTarget != null) throw StaleSyncWorkException()
        return binding
    }
    private fun transaction(change: (JournalRecord) -> JournalRecord) {
        manifest.update { raw ->
            val state = decodeExisting(raw)
            collect(state)
            JournalCodec.encode(change(state))
        }
    }
    private fun <T> inspect(read: (JournalRecord) -> T): T = manifest.inspect { read(decodeExisting(it)) }
    private fun decodeExisting(raw: ByteArray?) = JournalCodec.decode(raw ?: throw JournalFormatException())

    private fun saveLocal(document: VaultDocument): BlobRef {
        val bytes = VaultCodec.encode(document)
        return try { saveBlob(bytes, BlobKind.LOCAL) } finally { bytes.fill(0) }
    }
    private fun saveDocument(document: SyncDocument): BlobRef {
        val bytes = SyncDocumentCodec.encode(document)
        return try { saveBlob(bytes, BlobKind.SNAPSHOT) } finally { bytes.fill(0) }
    }
    private fun readLocal(ref: BlobRef): VaultDocument {
        val bytes = readBlob(ref)
        return try { VaultCodec.decode(bytes) } finally { bytes.fill(0) }
    }
    private fun readDocument(ref: BlobRef): SyncDocument {
        val bytes = readBlob(ref)
        return try { SyncDocumentCodec.decode(bytes) } finally { bytes.fill(0) }
    }

    private fun saveBlob(raw: ByteArray, kind: BlobKind): BlobRef {
        val id = newId()
        val bytes = if (kind == BlobKind.UPLOAD) raw.copyOf() else deviceKey.useBytes { Envelope.seal(raw, it, blobContext(id, kind)) }
        try {
            require(bytes.size <= SyncPayload.MAX_CIPHERTEXT)
            FileChannel.open(path(id), CREATE_NEW, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            return BlobRef(id, digest(bytes), kind)
        } finally { bytes.fill(0) }
    }
    private fun readBlob(ref: BlobRef): ByteArray {
        val file = path(ref.id)
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(file) !in 58..SyncPayload.MAX_CIPHERTEXT.toLong()) throw JournalFormatException()
        val bytes = Files.readAllBytes(file)
        try {
            if (digest(bytes) != ref.digest) throw JournalFormatException()
            return if (ref.kind == BlobKind.UPLOAD) bytes.copyOf()
                else deviceKey.useBytes { Envelope.open(bytes, it, blobContext(ref.id, ref.kind)) }
        } finally { bytes.fill(0) }
    }
    private fun collect(state: JournalRecord): Int {
        val keep = state.refs().map { it.id }.toSet()
        var count = 0
        Files.newDirectoryStream(objects, "*.bin").use { stream -> stream.forEach { file ->
            val id = file.fileName.toString().removeSuffix(".bin")
            val valid = runCatching { canonicalId(id) }.isSuccess
            if (valid && id !in keep && Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.delete(file); count++
            }
        } }
        // A killed process can leave an encrypted manifest temporary. No active writer can own it
        // while this manifest transaction lock is held; the current writer creates its temp later.
        Files.newDirectoryStream(folder, ".state.bin-*.tmp").use { stream -> stream.forEach { file ->
            if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { Files.delete(file); count++ }
        } }
        return count
    }
    private fun path(id: String): Path { canonicalId(id); return objects.resolve("$id.bin") }
    private fun blobContext(id: String, kind: BlobKind) = "$CONTEXT:blob:$kind:$id"
    override fun close() { manifest.close(); deviceKey.close() }
    override fun toString() = "SyncJournalStore([REDACTED])"
    private fun newId() = UUID.randomUUID().toString()
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    companion object { private const val CONTEXT = "xallor:sync-journal:v1" }
}
