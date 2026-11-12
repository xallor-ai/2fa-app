package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.*
import com.xallor.vault.VaultTime

/** Blocking transport. The host supplies serialized session refresh and cancellable calls. */
interface SyncRemote {
    fun head(): SyncHead
    fun snapshot(): SyncSnapshot
    fun authorize(request: SyncAuthorize): SyncHead
    fun write(request: SyncWrite): SyncReceipt
}

enum class SyncRejection { REVISION, AUTHORIZATION, RESET }
class SyncRejectedException(val reason: SyncRejection) : IllegalStateException("Sync request rejected: $reason")
enum class SyncRunResult { UP_TO_DATE, PROGRESS, DISABLED, RESET_REQUIRED, WAITING_UNDO, NEEDS_RESOLUTION, RETRY }

/**
 * One bounded reconciliation round, off the UI thread. Owns neither store, root nor transport.
 * A host schedules subsequent rounds/backoff; this class never sleeps or refreshes sessions itself.
 * Only journal-persisted requests go on the wire. Unknown outcomes leave that exact request intact.
 * Conflicts stop here without choosing a side; a separate user-resolution workflow is required.
 */
class SyncRunner(private val store: SyncJournalStore, private val key: AccountVaultKey,
    private val remote: SyncRemote, private val clock: () -> VaultTime, private val ensureActive: () -> Unit = {}) {

    @Synchronized fun run(): SyncRunResult {
        ensureActive()
        val initial = store.status()
        if (!initial.enabled) return SyncRunResult.DISABLED
        require(initial.scope == key.scope) { "Sync account mismatch" }
        if (initial.resetTarget != null) return SyncRunResult.RESET_REQUIRED
        val lease = store.acquire()
        return try { reconcile(lease) }
        catch (_: LocalRevisionException) { SyncRunResult.RETRY }
        catch (_: StaleMergeReviewException) { SyncRunResult.RETRY }
        catch (_: UndoPendingException) { SyncRunResult.WAITING_UNDO }
    }

    private fun active(lease: SyncLease) {
        ensureActive()
        if (store.acquire() != lease) throw StaleSyncWorkException()
    }
    private fun observe(lease: SyncLease, head: SyncHead): Boolean {
        active(lease)
        return store.observe(lease, head) == SyncObservation.CURRENT
    }
    private fun authorize(lease: SyncLease, head: SyncHead): SyncHead {
        active(lease)
        val proof = key.managementProof().use { it.useBytes(WireBytes::encode) }
        val authorized = remote.authorize(SyncAuthorize(head.version.generation, head.version.epoch, proof))
        active(lease)
        require(authorized.scope == lease.scope && authorized.enabled && !authorized.requiresConfirmation &&
            sameEra(head.version, authorized.version)) { "Unexpected sync authorization" }
        return authorized
    }
    private fun reconcile(lease: SyncLease): SyncRunResult {
        active(lease)
        var head = remote.head()
        if (!observe(lease, head)) return SyncRunResult.RESET_REQUIRED
        if (!head.enabled) {
            head = authorize(lease, head)
            if (!observe(lease, head)) return SyncRunResult.RESET_REQUIRED
        }
        store.readReview(lease)?.use { review ->
            if (!review.approved) return SyncRunResult.NEEDS_RESOLUTION
            active(lease)
            store.commitReview(lease, review.id, review.revision, key, clock())
            return upload(lease, head, checkNotNull(store.pending(lease)))
        }
        val pending = store.pending(lease)
        if (pending != null) {
            val outcome = upload(lease, head, pending)
            if (outcome != SyncRunResult.RETRY) return outcome
            // A revision rejection is definitive: download before replacing the obsolete CAS.
        } else if (store.status().caughtUp) return SyncRunResult.UP_TO_DATE

        active(lease)
        val downloaded = remote.snapshot()
        if (!observe(lease, downloaded.head)) return SyncRunResult.RESET_REQUIRED
        require(downloaded.head.enabled) { "Sync snapshot is not enabled" }
        if (pending != null && downloaded.head.version.revision <= pending.expected.revision) return SyncRunResult.RETRY
        val revision = store.status().localRevision
        val time = clock()
        SyncEncryption.open(downloaded, key).use { remoteDocument ->
            store.readBase(lease).use { base -> store.readLocal().use { local ->
                SyncProjection.fromLocal(local, base, time).use { branch ->
                    VaultMergePlan.create(base, branch, remoteDocument, time.wallMillis).use { plan ->
                        if (plan.conflicts.isNotEmpty()) {
                            active(lease); store.holdReview(lease, revision, downloaded.head, remoteDocument, time)
                            return SyncRunResult.NEEDS_RESOLUTION
                        }
                        plan.resolve().use { candidates ->
                            if (candidates.collisions.isNotEmpty()) {
                                active(lease); store.holdReview(lease, revision, downloaded.head, remoteDocument, time)
                                return SyncRunResult.NEEDS_RESOLUTION
                            }
                            candidates.finish().use { merged ->
                                active(lease)
                                if (pending == null && sameDocument(merged, remoteDocument)) {
                                    store.acceptDownload(lease, revision, downloaded.head, remoteDocument, time)
                                    return SyncRunResult.UP_TO_DATE
                                }
                                store.stage(lease, revision, downloaded.head, remoteDocument, merged, key, time, pending?.operationId)
                            }
                        }
                    }
                }
            } }
        }
        return upload(lease, downloaded.head, checkNotNull(store.pending(lease)))
    }

    private fun upload(lease: SyncLease, head: SyncHead, request: SyncWrite): SyncRunResult {
        active(lease)
        try {
            val receipt = try { remote.write(request) }
            catch (failure: SyncRejectedException) {
                if (failure.reason != SyncRejection.AUTHORIZATION) throw failure
                val authorized = authorize(lease, head)
                if (!observe(lease, authorized)) return SyncRunResult.RESET_REQUIRED
                active(lease)
                remote.write(request)
            }
            active(lease)
            store.acknowledge(lease, receipt)
            return if (store.status().caughtUp) SyncRunResult.UP_TO_DATE else SyncRunResult.PROGRESS
        } catch (failure: SyncRejectedException) {
            return when (failure.reason) {
                SyncRejection.REVISION -> SyncRunResult.RETRY
                SyncRejection.RESET -> {
                    active(lease)
                    if (observe(lease, remote.head())) SyncRunResult.RETRY else SyncRunResult.RESET_REQUIRED
                }
                SyncRejection.AUTHORIZATION -> throw failure
            }
        }
    }
}

internal fun sameDocument(a: SyncDocument, b: SyncDocument): Boolean {
    val tokens = b.vault.entries.associateBy { it.id }
    return a.deletedGroups == b.deletedGroups && a.vault.extensions == b.vault.extensions &&
        a.vault.groups.associateBy { it.id } == b.vault.groups.associateBy { it.id } &&
        a.vault.deletions.associateBy { it.tokenId } == b.vault.deletions.associateBy { it.tokenId } &&
        a.vault.entries.size == tokens.size && a.vault.entries.all { sameToken(it, tokens[it.id]) }
}
