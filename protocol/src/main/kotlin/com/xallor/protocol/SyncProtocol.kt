package com.xallor.protocol

import kotlinx.serialization.Serializable
import java.util.Base64

/** JSON clients must round-trip versions without IEEE-754 precision loss. */
const val MAX_JSON_SAFE_INTEGER: Long = 9_007_199_254_740_991L

@Serializable data class SyncVersion(val generation: String,val epoch: Long,val revision: Long) {
    init { requireCanonicalId(generation); require(epoch in 1..MAX_JSON_SAFE_INTEGER && revision in 0..MAX_JSON_SAFE_INTEGER) { "Invalid sync version" } }
}
@Serializable data class SyncHead(val scope: AccountScope,val version: SyncVersion,val enabled: Boolean,val requiresConfirmation: Boolean=false) {
    init { require(!requiresConfirmation || !enabled) { "Invalid sync status" } }
}
@Serializable data class SyncSnapshot(val head: SyncHead,val ciphertext: String?=null) {
    init {
        require((head.version.revision==0L)==(ciphertext==null)) { "Invalid snapshot state" }
        ciphertext?.let(SyncPayload::validate)
    }
    override fun toString()="SyncSnapshot([REDACTED])"
}
@Serializable data class SyncAuthorize(val generation: String,val epoch: Long,val managementProof: String,val recreate: Boolean=false) {
    init { requireCanonicalId(generation); require(epoch in 1..MAX_JSON_SAFE_INTEGER); WireBytes.decode(managementProof,32).fill(0) }
    override fun toString()="SyncAuthorize([REDACTED])"
}
@Serializable data class SyncWrite(val expected: SyncVersion,val operationId: String,val ciphertext: String) {
    init { requireCanonicalId(operationId); require(expected.revision<MAX_JSON_SAFE_INTEGER); SyncPayload.validate(ciphertext) }
    override fun toString()="SyncWrite([REDACTED])"
}
@Serializable data class SyncClear(val expected: SyncVersion,val operationId: String,val managementProof: String) {
    init { requireCanonicalId(operationId); require(expected.epoch<MAX_JSON_SAFE_INTEGER); WireBytes.decode(managementProof,32).fill(0) }
    override fun toString()="SyncClear([REDACTED])"
}
@Serializable data class SyncReceipt(val head: SyncHead,val operationId: String) {
    init { requireCanonicalId(operationId) }
}

/** A bounded opaque AEAD envelope; the server never receives its plaintext format. */
object SyncPayload {
    const val MAX_CIPHERTEXT=8*1024*1024+58
    const val MAX_JSON=12*1024*1024
    fun encode(bytes: ByteArray): String {
        require(bytes.size in 58..MAX_CIPHERTEXT) { "Invalid sync payload" }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
    fun decode(value: String): ByteArray {
        require(value.length in 78..((MAX_CIPHERTEXT*8+5)/6)) { "Invalid sync payload" }
        val bytes=try { Base64.getUrlDecoder().decode(value) } catch (_: IllegalArgumentException) { throw IllegalArgumentException("Invalid sync payload") }
        if(bytes.size !in 58..MAX_CIPHERTEXT || encode(bytes)!=value) { bytes.fill(0); throw IllegalArgumentException("Invalid sync payload") }
        return bytes
    }
    fun validate(value: String) { decode(value).fill(0) }
}
