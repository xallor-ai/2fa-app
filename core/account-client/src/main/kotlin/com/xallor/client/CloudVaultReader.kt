package com.xallor.client

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.AccountScope
import com.xallor.protocol.SessionReply
import com.xallor.protocol.SyncHead
import com.xallor.sync.SyncDocument
import com.xallor.sync.SyncEncryption
import java.io.Closeable

/** Read-only client path for trusted desktop/web cards; never authorizes, writes or clears cloud data. */
class CloudVaultSnapshot internal constructor(val head: SyncHead, private val document: SyncDocument) : Closeable {
    fun copyDocument(): SyncDocument = document.copyOwned()
    override fun close() = document.close()
    override fun toString() = "CloudVaultSnapshot([REDACTED])"
}

/**
 * Platform-neutral cloud reader. Authentication/session storage and platform crypto adapters
 * stay outside this class; the caller owns the root key and must close the returned snapshot.
 */
class CloudVaultReader(endpoint: AccountEndpoint) : Closeable {
    private val api = AccountClient(endpoint)
    @Volatile private var closed = false
    private fun active() { check(!closed) { "Cloud reader is closed" } }

    fun read(session: SessionReply, root: AccountVaultKey): CloudVaultSnapshot {
        active(); require(session.account.scope == root.scope)
        val scope: AccountScope = root.scope
        val head = api.syncHead(session.accessToken, scope).execute()
        require(head.enabled && !head.requiresConfirmation && head.version.revision > 0)
        val snapshot = api.syncSnapshot(session.accessToken, scope).execute()
        require(snapshot.head == head)
        var decoded: SyncDocument? = null
        try {
            decoded = SyncEncryption.open(snapshot, root)
            active()
            require(api.syncHead(session.accessToken, scope).execute() == head)
            return CloudVaultSnapshot(head, checkNotNull(decoded)).also { decoded = null }
        } finally { decoded?.close() }
    }

    override fun close() { closed = true; api.close() }
    override fun toString() = "CloudVaultReader([REDACTED])"
}
