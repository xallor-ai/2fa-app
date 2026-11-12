package com.xallor.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.UUID

/** Public identity, never a username/email and never inferred from a display label. */
@Serializable
data class AccountScope(val accountId: String, val vaultId: String) {
    init { requireCanonicalId(accountId); requireCanonicalId(vaultId) }
}

@Serializable
data class PasswordParameters(val salt: String, val profile: String = PROFILE) {
    init {
        require(profile == PROFILE) { "Unsupported password profile" }
        WireBytes.decode(salt, 32)
    }
    companion object { const val PROFILE = "argon2id-v19-m65536-t3-p1-hkdf-sha256-v1" }
}

/** Ciphertexts and public parameters only. Auth credentials and recovery keys must never be fields here. */
@Serializable
data class AccountKeyBundle(
    val scope: AccountScope,
    val password: PasswordParameters,
    val recoveryId: String,
    val passwordWrap: String,
    val recoveryWrap: String,
    val version: Int = 1,
) {
    init {
        require(version == 1) { "Unsupported account key format" }
        requireCanonicalId(recoveryId)
        WireBytes.decode(passwordWrap, WRAPPED_KEY_SIZE)
        WireBytes.decode(recoveryWrap, WRAPPED_KEY_SIZE)
    }
    // Safe even if someone accidentally logs the network object.
    override fun toString() = "AccountKeyBundle([REDACTED])"
    companion object { const val WRAPPED_KEY_SIZE = 90 }
}

object AccountKeyCodec {
    const val MAX_BYTES = 4096
    private val json = Json { encodeDefaults = true }
    fun encode(bundle: AccountKeyBundle): ByteArray =
        json.encodeToString(AccountKeyBundle.serializer(), bundle).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): AccountKeyBundle {
        if (bytes.size !in 1..MAX_BYTES) throw IllegalArgumentException("Invalid account key bundle")
        return try {
            // Reject malformed UTF-8 rather than silently repairing network input.
            val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            json.decodeFromString(AccountKeyBundle.serializer(), text)
        } catch (_: Exception) { throw IllegalArgumentException("Invalid account key bundle") }
    }
}

object WireBytes {
    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun decode(value: String, expectedSize: Int): ByteArray {
        require(expectedSize in 1..AccountKeyCodec.MAX_BYTES) { "Invalid binary size" }
        require(value.length == (expectedSize * 8 + 5) / 6) { "Invalid binary value" }
        val bytes = try { Base64.getUrlDecoder().decode(value) }
            catch (_: IllegalArgumentException) { throw IllegalArgumentException("Invalid binary value") }
        if (bytes.size != expectedSize || encode(bytes) != value) {
            bytes.fill(0)
            throw IllegalArgumentException("Invalid binary value")
        }
        return bytes
    }
}

fun requireCanonicalId(value: String) {
    require(value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)) {
        "Invalid identity"
    }
}
