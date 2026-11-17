package com.xallor.app.account

import com.xallor.account.AccountLocalState
import com.xallor.account.AccountVaultKey
import com.xallor.protocol.AccountScope
import com.xallor.sync.*
import com.xallor.vault.VaultTime
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Implemented by the same owned account worker used for foreground operations. */
internal interface AutoSyncAccountSession : Closeable {
    val value: AccountLocalState
    fun active()
    fun <T> withJournal(block: (SyncJournalStore) -> T): T
    fun reconcileBinding(journal: SyncJournalStore)
    fun pendingCloud(scope: AccountScope): PendingCloudUi?
    fun remote(root: AccountVaultKey): SyncRemote
}

/** One IO cycle. No persistent key/session ownership, UI publication or scheduling. */
internal class AccountSyncCycle(
    private val operations: Mutex,
    private val open: (checkpoint: () -> Unit) -> AutoSyncAccountSession,
    private val clock: () -> VaultTime,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoSyncWork {
    override suspend fun run(checkpoint: () -> Unit): AutoSyncUpdate {
        var result: SyncRunResult? = null
        var failure: Exception? = null
        var changed = false
        var pending: PendingCloudUi? = null
        try {
            withContext(dispatcher) { operations.withLock {
                checkpoint()
                open(checkpoint).use { worker ->
                    worker.active()
                    worker.withJournal { journal ->
                        val before = journal.status().localRevision
                        try {
                            worker.reconcileBinding(journal)
                            val value = worker.value
                            val root = value.root
                            result = when {
                                value.session == null || root == null -> SyncRunResult.DISABLED
                                worker.pendingCloud(root.scope).also { pending = it } != null -> SyncRunResult.NEEDS_RESOLUTION
                                !value.syncEnabled -> SyncRunResult.DISABLED
                                else -> value.copyOwned(recovery = null).use { material ->
                                    // Refresh may replace/close worker.value, never this runner's key.
                                    val runnerRoot = checkNotNull(material.root)
                                    SyncRunner(journal, runnerRoot, worker.remote(runnerRoot), clock, worker::active).run()
                                }
                            }
                        } finally {
                            changed = runCatching { journal.status().localRevision != before }.getOrDefault(false)
                        }
                    }
                }
            } }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { failure = error }
        return AutoSyncUpdate(result, failure, changed, pending)
    }
}
