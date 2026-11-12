package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.*

class StaleResetPreviewException : IllegalStateException("Reset preview has changed")

/** Preview persists a local gate; only explicit confirmation sends a recreate authorization. */
class ResetRecovery(private val store: SyncJournalStore, private val key: AccountVaultKey,
    private val remote: SyncRemote, private val active: () -> Unit = {}) {
    fun preview(): SyncHead {
        active()
        val head=remote.head()
        active()
        require(head.scope==key.scope)
        store.holdReset(head)
        return head
    }

    fun confirm(shown: SyncHead) {
        active()
        require(shown.scope==key.scope)
        if(store.status().resetTarget!=shown.version) throw StaleResetPreviewException()
        val current=remote.head()
        active()
        if(current!=shown) throw StaleResetPreviewException()
        val proof=key.managementProof().use { it.useBytes(WireBytes::encode) }
        val authorized=remote.authorize(SyncAuthorize(shown.version.generation,shown.version.epoch,proof,recreate=true))
        active()
        if(authorized.scope!=shown.scope || authorized.version!=shown.version || !authorized.enabled || authorized.requiresConfirmation)
            throw StaleResetPreviewException()
        // If killed after server authorization, the persisted gate survives; another preview/confirmation is required.
        store.confirmReset(authorized)
    }
}
