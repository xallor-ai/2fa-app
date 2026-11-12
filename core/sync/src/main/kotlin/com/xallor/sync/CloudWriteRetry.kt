package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.*

/** Authorize a new session if necessary, then retry exactly once. Never recreate or rebase a user action. */
class CloudWriteRetry(private val key: AccountVaultKey, private val remote: SyncRemote,
    private val active: () -> Unit = {}) {
    fun send(request: SyncWrite): SyncReceipt {
        active()
        return try { remote.write(request).also { active() } }
        catch (failure: SyncRejectedException) {
            if(failure.reason!=SyncRejection.AUTHORIZATION) throw failure
            active()
            val head=remote.head()
            active()
            require(head.scope==key.scope)
            if(!head.enabled || head.requiresConfirmation || head.version.generation!=request.expected.generation || head.version.epoch!=request.expected.epoch)
                throw SyncRejectedException(SyncRejection.RESET)
            if(head.version!=request.expected) throw SyncRejectedException(SyncRejection.REVISION)
            val proof=key.managementProof().use { it.useBytes(WireBytes::encode) }
            val authorized=remote.authorize(SyncAuthorize(head.version.generation,head.version.epoch,proof))
            active()
            require(authorized==head) { "Unexpected sync authorization" }
            remote.write(request).also { active() }
        }
    }
}
