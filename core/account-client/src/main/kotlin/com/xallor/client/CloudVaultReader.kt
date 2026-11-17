package com.xallor.client

import com.xallor.account.AccountVaultKey
import com.xallor.protocol.AccountScope
import com.xallor.protocol.SessionReply
import com.xallor.protocol.SyncHead
import com.xallor.sync.SyncDocument
import com.xallor.sync.SyncEncryption
import java.io.Closeable
import java.util.concurrent.CancellationException

/** Read-only client path for trusted desktop/web cards; never authorizes, writes or clears cloud data. */
class CloudVaultSnapshot internal constructor(val head: SyncHead, private val document: SyncDocument) : Closeable {
    private var closed = false
    @Synchronized fun copyDocument(): SyncDocument {
        check(!closed) { "Cloud snapshot is closed" }
        return document.copyOwned()
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        document.close()
    }
    override fun toString() = "CloudVaultSnapshot([REDACTED])"
}

/**
 * Platform-neutral cloud reader. Authentication/session storage and platform crypto adapters
 * stay outside this class; the caller owns the root key and must close the returned snapshot.
 * Closing cancels in-flight HTTP and rejects unpublished results. A published snapshot belongs
 * to its caller and survives reader close; closing the reader does not close the caller's key.
 */
class CloudVaultReader(endpoint: AccountEndpoint) : Closeable {
    private val api = AccountClient(endpoint)
    private val lifecycle = Any()
    @Volatile private var closed = false
    private fun active() {
        if (closed || Thread.currentThread().isInterrupted) throw CancellationException("Cloud reader cancelled")
    }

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
            return synchronized(lifecycle) {
                active()
                CloudVaultSnapshot(head, checkNotNull(decoded)).also { decoded = null }
            }
        } finally { decoded?.close() }
    }

    override fun close() {
        synchronized(lifecycle) { closed = true }
        api.close()
    }
    override fun toString() = "CloudVaultReader([REDACTED])"
}
