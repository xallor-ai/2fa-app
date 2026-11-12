package com.xallor.client

import com.xallor.account.AccountKeys
import com.xallor.account.AccountLocalState
import com.xallor.account.AccountVaultKey
import com.xallor.account.RecoveryKey
import com.xallor.protocol.*
import com.xallor.sync.SyncDocument
import com.xallor.sync.SyncEncryption
import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

class NoCloudRecoveryDataException : IllegalStateException("No recoverable cloud data")
class CloudRecoveryChangedException : IllegalStateException("Cloud recovery preview is stale")

/** Owned in-memory material. The host must close previews on leave/cancel and encrypt copies before persistence. */
class CloudRecoveryPreview internal constructor(internal val owner: Any, val head: SyncHead,
    private val document: SyncDocument, private val account: AccountLocalState) : Closeable {
    private var closed = false
    @Synchronized fun copySnapshot(): SyncDocument { check(!closed); return document.copyOwned() }
    @Synchronized fun copyAccount(): AccountLocalState { check(!closed); return account.copyOwned() }
    @Synchronized override fun close() {
        if (closed) return
        closed = true; document.close(); account.close()
    }
    override fun toString() = "CloudRecoveryPreview([REDACTED])"
}

/**
 * Independent recovery reader: no dependency on the old device key, files or running sync queue.
 * Login/code verification may create a server session; no sync authorize/write/clear is performed.
 * Call on a worker thread. close() cancels I/O and rejects unpublished results. Returned previews
 * belong to the caller and survive client close until explicitly closed; close is not remote logout.
 */
class CloudRecoveryClient(endpoint: AccountEndpoint, private val now: () -> Long = System::currentTimeMillis) : Closeable {
    private val api = AccountClient(endpoint)
    private val origin = endpoint.origin
    private val gate = Any()
    private val busy = AtomicBoolean(false)
    @Volatile private var closed = false
    private var identity = Any()
    private var challenge: Pair<String, ChallengeReply>? = null
    private var emailSession: SessionReply? = null

    private fun active() { if (closed || Thread.currentThread().isInterrupted) throw CancellationException("Cloud recovery cancelled") }
    private fun <T> operation(block: () -> T): T {
        active(); check(busy.compareAndSet(false, true)) { "Cloud recovery is busy" }
        return try { active(); block() } finally { busy.set(false) }
    }
    private fun resetIdentity() = synchronized(gate) {
        active(); identity = Any(); challenge = null; emailSession = null
    }

    fun requestEmailCode(email: String) = operation {
        resetIdentity()
        val normalized = AccountInput.email(email)
        val sent = api.startEmail(EmailStart(normalized, EmailPurpose.LOGIN)).execute()
        synchronized(gate) { active(); challenge = normalized to sent }
    }

    /** Only establishes identity. It deliberately returns no document, root key or recovery preview. */
    fun loginEmail(email: String, code: String): AccountInfo = operation {
        val normalized = AccountInput.email(email)
        val sent = synchronized(gate) { active(); checkNotNull(challenge) }
        require(sent.first == normalized && sent.second.expiresAt > now()) { "Request a new recovery code" }
        require(code.length == 6 && code.all { it in '0'..'9' }) { "Invalid recovery code" }
        val session = checkNotNull(api.verifyEmail(EmailVerify(sent.second.challengeId, code)).execute().session)
        require(session.account.email == normalized) { "Recovery account mismatch" }
        synchronized(gate) { active(); emailSession = session; challenge = null }
        session.account
    }

    fun recoverPassword(email: String, password: CharArray): CloudRecoveryPreview = try {
        operation {
            resetIdentity()
            val normalized = AccountInput.email(email)
            val parameters = api.parameters(ParametersRequest(normalized)).execute()
            AccountKeys.derivePassword(parameters.scope, parameters.password, password).use { derived ->
                active()
                val session = derived.authenticationMaterial().use { it.useBytes { material ->
                    api.passwordLogin(PasswordLogin(normalized, WireBytes.encode(material)), parameters.scope).execute()
                } }
                val keys = keys(session)
                derived.unlock(keys.bundle).use { root -> load(session, keys, root) }
            }
        }
    } finally { password.fill('\u0000') }

    /** Email login alone cannot decrypt. A failed secret leaves the authenticated identity available for retry. */
    fun recoverAfterEmail(secret: CharArray, recoveryKey: Boolean): CloudRecoveryPreview = try {
        operation {
            val session = synchronized(gate) { active(); checkNotNull(emailSession) { "Email login required" } }
            val keys = keys(session)
            if (recoveryKey) RecoveryKey.parse(secret).use { recovery ->
                recovery.unlock(keys.bundle).use { root -> load(session, keys, root, recovery) }
            } else AccountKeys.derivePassword(keys.bundle.scope, keys.bundle.password, secret).use { derived ->
                active(); derived.unlock(keys.bundle).use { root -> load(session, keys, root) }
            }
        }
    } finally { secret.fill('\u0000') }

    private fun keys(session: SessionReply): KeyBundleReply {
        active()
        val keys = api.keys(session.accessToken, session.account.scope).execute()
        require(keys.revision == session.account.keyRevision) { "Recovery identity changed" }
        return keys
    }

    private fun load(session: SessionReply, keys: KeyBundleReply, root: AccountVaultKey,
        recovery: RecoveryKey? = null): CloudRecoveryPreview {
        active()
        val head = api.syncHead(session.accessToken, session.account.scope).execute()
        if (!head.enabled || head.requiresConfirmation || head.version.revision == 0L) throw NoCloudRecoveryDataException()
        val snapshot = api.syncSnapshot(session.accessToken, session.account.scope).execute()
        if (snapshot.head != head) throw CloudRecoveryChangedException()
        var decoded: SyncDocument? = null
        var account: AccountLocalState? = null
        try {
            decoded = SyncEncryption.open(snapshot, root)
            if (decoded.vault.entries.isEmpty()) throw NoCloudRecoveryDataException()
            active()
            if (api.syncHead(session.accessToken, session.account.scope).execute() != head) throw CloudRecoveryChangedException()
            account = AccountLocalState(origin, session, keys.bundle).use { it.copyOwned(root = root, recovery = recovery) }
            return synchronized(gate) {
                active()
                CloudRecoveryPreview(identity, head, checkNotNull(decoded), checkNotNull(account)).also { decoded = null; account = null }
            }
        } finally { decoded?.close(); account?.close() }
    }

    /** Revalidate before preparing local replacement; this does not lock the remote or promise it cannot change later. */
    fun requireCurrent(preview: CloudRecoveryPreview) = operation {
        synchronized(gate) { active(); check(preview.owner === identity) { "Recovery preview belongs to another login" } }
        preview.copyAccount().use { account ->
            val session = checkNotNull(account.session)
            val keys = keys(session)
            if (keys.bundle != account.bundle || api.syncHead(session.accessToken, session.account.scope).execute() != preview.head)
                throw CloudRecoveryChangedException()
            active()
        }
    }

    override fun close() {
        synchronized(gate) { closed = true; challenge = null; emailSession = null; identity = Any() }
        api.close()
    }
    override fun toString() = "CloudRecoveryClient([REDACTED])"
}
