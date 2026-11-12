package com.xallor.client

import com.xallor.protocol.*
import com.xallor.sync.*

/** Host owns the client, access provider and executor; no implicit refresh or automatic retry. */
class AccountSyncRemote(private val client: AccountClient, private val scope: AccountScope,
    private val access: () -> String, private val executor: Executor = DirectExecutor) : SyncRemote {
    interface Executor { fun <T> execute(call: AccountCall<T>): T }
    private object DirectExecutor : Executor {
        override fun <T> execute(call: AccountCall<T>): T = call.execute()
    }
    private fun <T> execute(call: AccountCall<T>): T = call.use { executor.execute(it) }
    override fun head() = execute(client.syncHead(access(), scope))
    override fun snapshot() = execute(client.syncSnapshot(access(), scope))
    override fun authorize(request: SyncAuthorize) = execute(client.authorizeSync(access(), request, scope))
    override fun write(request: SyncWrite): SyncReceipt = try {
        execute(client.writeSnapshot(access(), request, scope))
    } catch (failure: AccountClientException) {
        throw when (failure.code) {
            "revision_conflict" -> SyncRejectedException(SyncRejection.REVISION)
            "sync_not_authorized" -> SyncRejectedException(SyncRejection.AUTHORIZATION)
            "sync_epoch_conflict", "sync_confirmation_required", "sync_reauthentication_required" -> SyncRejectedException(SyncRejection.RESET)
            else -> failure
        }
    }
    fun clear(request: SyncClear): SyncReceipt = execute(client.clearSync(access(), request, scope))
}
