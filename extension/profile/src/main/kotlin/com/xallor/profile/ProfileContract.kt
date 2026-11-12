package com.xallor.profile

/** Display-only metadata. Never evidence of account ownership, nor an OTP credential identity. */
data class ProfileBinding(
    val provider: String,
    val host: String,
    val remoteId: String,
    val login: String,
    val fetchedAt: Long,
    val paused: Boolean = false,
) {
    init {
        require(provider.matches(Regex("[a-z][a-z0-9-]{0,63}")))
        require(host.matches(Regex("[a-z0-9]+(?:[.-][a-z0-9]+)*")) && host.length <= 253)
        require(remoteId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(login.isNotBlank() && login.length <= 256 && login.none(Char::isISOControl))
        require(fetchedAt >= 0)
    }
    val associationKind: String get() = "label_lookup"
    val schemaVersion: Int get() = 1
    override fun toString() = "ProfileBinding([REDACTED])"
}

/** No secret, OTP, full URI, vault handle, alias, group, URL or authentication token crosses this API.
 * revision is a host-owned entry generation, not a whole-vault/cloud revision or credential digest. */
data class ProfileTarget(val entryId: String, val revision: Long, val issuer: String,
                         val accountLabel: String, val binding: ProfileBinding? = null) {
    init {
        require(entryId.isNotBlank() && entryId.length <= 128 && revision >= 0)
        require(issuer.length <= 256 && issuer.none(Char::isISOControl))
        require(accountLabel.isNotBlank() && accountLabel.length <= 256 && accountLabel.none(Char::isISOControl))
    }
    override fun toString() = "ProfileTarget([REDACTED])"
}
enum class ProfileSource { STANDARD_QR, GOOGLE_IMPORT, MANUAL, BACKUP }
data class ScanContext(val source: ProfileSource, val labelIssuer: String?, val pristine: Boolean,
                       val committedAt: Long, val networkAllowedAtCommit: Boolean) {
    init { require(committedAt >= 0) }
    override fun toString() = "ScanContext([REDACTED])"
}
sealed interface ProfileResult {
    data class Found(val remoteId: String, val login: String) : ProfileResult {
        override fun toString() = "Found([REDACTED])"
    }
    data class RetryAfter(val millis: Long) : ProfileResult
    data object Missing : ProfileResult
    data object Unsupported : ProfileResult
}
interface ProfileAdapter {
    val provider: String
    val host: String
    fun accepts(target: ProfileTarget, scan: ScanContext): Boolean
    suspend fun resolve(target: ProfileTarget): ProfileResult
    suspend fun refresh(binding: ProfileBinding): ProfileResult
}

enum class ProfileChange { DISPLAY, CHECKED, PAUSED }
/** CHECKED only advances local freshness; the host must not enqueue an unchanged cloud write. */
data class ProfilePatch(val expected: ProfileTarget, val binding: ProfileBinding, val change: ProfileChange) {
    override fun toString() = "ProfilePatch([REDACTED])"
}
interface ProfileHost {
    fun current(entryId: String): ProfileTarget?
    /** Atomically compare the complete expected target/revision and apply only binding metadata.
     * Must reject locked/deleted/rebound records. Never edit alias, key, parameters, group or entry ID. */
    suspend fun applyIfCurrent(patch: ProfilePatch): Boolean
}
data class ProfileSession(val identity: String?, val unlocked: Boolean, val networkAllowed: Boolean) {
    val allowed: Boolean get() = identity != null && unlocked && networkAllowed
    override fun toString() = "ProfileSession([REDACTED])"
}
data class ProfilePolicy(val candidateWindow: Long = 300_000, val ttl: Long = 86_400_000,
                         val timeout: Long = 5_000, val retryDelay: Long = 5_000,
                         val maxAttempts: Int = 3, val concurrency: Int = 2) {
    init {
        require(candidateWindow in 1..300_000 && ttl > 0 && timeout in 1..60_000 && retryDelay in 1..86_400_000)
        require(maxAttempts in 1..3 && concurrency in 1..2)
    }
}
