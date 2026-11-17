package com.xallor.model

import java.io.Closeable
import java.util.UUID

/** Avoid generated toString/copy/component methods exposing sensitive material. */
class SecretBytes(bytes: ByteArray) : Closeable {
    private var value: ByteArray? = bytes.copyOf()

    init { require(bytes.size in 10..128) { "Invalid secret length" } }

    /**
     * Borrows an isolated copy, cleared when the callback exits. Closing revokes
     * new borrows; owners must still fence publication of results already in flight.
     */
    fun <T> useBytes(block: (ByteArray) -> T): T {
        // Callbacks may perform bulk crypto. Only admission and copying hold the
        // monitor, so close can revoke new borrows without waiting for computation.
        val temporary = synchronized(this) {
            checkNotNull(value) { "Secret is closed" }.copyOf()
        }
        return try { block(temporary) } finally { temporary.fill(0) }
    }

    @Synchronized
    override fun close() { value?.fill(0); value = null }
    override fun toString() = "SecretBytes([REDACTED])"
}

enum class OtpAlgorithm(val hmac: String) {
    SHA1("HmacSHA1"), SHA256("HmacSHA256"), SHA512("HmacSHA512")
}

data class OtpParameters(
    val algorithm: OtpAlgorithm = OtpAlgorithm.SHA1,
    val digits: Int = 6,
    val periodSeconds: Int = 30,
) {
    init {
        require(digits == 6 || digits == 8) { "Unsupported digits" }
        require(periodSeconds in 1..86400) { "Invalid period" }
    }
}

class TokenEntry(
    val issuer: String,
    val accountLabel: String,
    val secret: SecretBytes,
    val parameters: OtpParameters = OtpParameters(),
    val id: String = UUID.randomUUID().toString(),
    val accountAlias: String? = null,
    val groupId: String? = null,
    val iconId: String? = null,
) : Closeable {
    init {
        require(validLabel(issuer, allowEmpty = true)) { "Invalid issuer" }
        require(validLabel(accountLabel)) { "Invalid account label" }
        require(accountAlias == null || validLabel(accountAlias, allowEmpty = true)) { "Invalid alias" }
        UUID.fromString(id)
    }
    val displayAccount: String get() = accountAlias?.takeIf { it.isNotBlank() } ?: accountLabel
    override fun close() = secret.close()
    override fun toString() = "TokenEntry([REDACTED])"
}

fun validLabel(value: String, allowEmpty: Boolean = false): Boolean =
    value.length <= 256 && (allowEmpty || value.isNotBlank()) && value.none { it.isISOControl() }

