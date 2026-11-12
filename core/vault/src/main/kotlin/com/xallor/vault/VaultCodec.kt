package com.xallor.vault

import com.xallor.model.*
import com.xallor.otp.Base32
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.Closeable
import java.util.UUID

data class TokenGroup(val id: String = UUID.randomUUID().toString(), val name: String, val order: Int = 0) {
    init { UUID.fromString(id); require(validLabel(name)) { "Invalid group name" } }
}

/** Document owns its token secrets. Unknown extensions round-trip without execution. */
class VaultDocument(
    val entries: List<TokenEntry> = emptyList(),
    val groups: List<TokenGroup> = emptyList(),
    val extensions: JsonObject = JsonObject(emptyMap()),
    val deletions: List<TokenDeletion> = emptyList(),
    val pendingUndo: PendingUndo? = null,
) : Closeable {
    init {
        require(entries.size <= 10000 && groups.size <= 100) { "Vault limit exceeded" }
        require(entries.map { it.id }.toSet().size == entries.size) { "Duplicate token ID" }
        val groupIds = groups.map { it.id }.toSet()
        require(groupIds.size == groups.size) { "Duplicate group ID" }
        require(entries.all { it.groupId == null || it.groupId in groupIds }) { "Unknown group reference" }
        require(deletions.size <= 10000 && deletions.map { it.tokenId }.toSet().size == deletions.size) { "Invalid deletion history" }
        require(deletions.map { it.operationId }.toSet().size == deletions.size) { "Duplicate deletion operation" }
        val liveIds = entries.map { it.id }.toSet()
        require(deletions.none { it.tokenId in liveIds }) { "Deleted token is live" }
        require(pendingUndo == null || deletions.any { it.tokenId == pendingUndo.token.id && it.operationId == pendingUndo.operationId }) { "Undo has no deletion" }
    }
    fun copyOwned(entries: List<TokenEntry> = this.entries, groups: List<TokenGroup> = this.groups,
        extensions: JsonObject = this.extensions, deletions: List<TokenDeletion> = this.deletions,
        pendingUndo: PendingUndo? = this.pendingUndo): VaultDocument {
        val copies = mutableListOf<TokenEntry>()
        var undo: PendingUndo? = null
        try {
            entries.forEach { copies += it.ownedCopy() }
            undo = pendingUndo?.let { PendingUndo(it.token.ownedCopy(), it.operationId, it.startedElapsedMillis, it.bootId) }
            return VaultDocument(copies, groups, extensions, deletions, undo)
        } catch (error: Exception) { copies.forEach { it.close() }; undo?.close(); throw error }
    }
    override fun close() { entries.forEach { it.close() }; pendingUndo?.close() }
    override fun toString() = "VaultDocument([REDACTED])"
}

class VaultFormatException : IllegalArgumentException("Invalid or unsupported vault document")

object VaultCodec {
    private val json = Json { encodeDefaults = false; ignoreUnknownKeys = false; isLenient = false }
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun encode(document: VaultDocument): ByteArray {
        val dto = StoredDocument(version = if (document.deletions.isEmpty() && document.pendingUndo == null) 1 else 2,
            entries = document.entries.map(::stored), groups = document.groups.map { StoredGroup(it.id, it.name, it.order) }, extensions = document.extensions,
            deletions = document.deletions.map { StoredDeletion(it.tokenId, it.operationId, it.deletedAtMillis) },
            pendingUndo = document.pendingUndo?.let { StoredUndo(stored(it.token), it.operationId, it.startedElapsedMillis, it.bootId) })
        return json.encodeToString(dto).toByteArray(Charsets.UTF_8).also {
            if (it.size > MAX_BYTES) { it.fill(0); throw VaultFormatException() }
        }
    }

    private fun stored(entry: TokenEntry) = StoredToken(entry.id, entry.issuer, entry.accountLabel, entry.accountAlias,
        entry.secret.useBytes(Base32::encode), entry.parameters.algorithm.name,
        entry.parameters.digits, entry.parameters.periodSeconds, entry.groupId, entry.iconId)

    fun decode(bytes: ByteArray): VaultDocument {
        if (bytes.size > MAX_BYTES) throw VaultFormatException()
        val owned = mutableListOf<TokenEntry>()
        try {
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            val dto = json.decodeFromString<StoredDocument>(text)
            if (dto.version !in 1..2 || dto.entries.size > 10000 || dto.groups.size > 100 || dto.deletions.size > 10000 ||
                (dto.version == 1 && (dto.deletions.isNotEmpty() || dto.pendingUndo != null))) throw VaultFormatException()
            fun decodeToken(entry: StoredToken): TokenEntry {
                val raw = Base32.decode(entry.secret)
                var secret: SecretBytes? = null
                try {
                    secret = SecretBytes(raw)
                    val token = TokenEntry(entry.issuer, entry.account, secret,
                        OtpParameters(OtpAlgorithm.valueOf(entry.algorithm), entry.digits, entry.period),
                        entry.id, entry.alias, entry.groupId, entry.iconId)
                    owned += token
                    return token
                } catch (e: Exception) { secret?.close(); throw e }
                finally { raw.fill(0) }
            }
            val entries = dto.entries.map(::decodeToken)
            val undo = dto.pendingUndo?.let { PendingUndo(decodeToken(it.token), it.operationId, it.startedElapsedMillis, it.bootId) }
            return VaultDocument(entries, dto.groups.map { TokenGroup(it.id, it.name, it.order) }, dto.extensions,
                dto.deletions.map { TokenDeletion(it.tokenId, it.operationId, it.deletedAtMillis) }, undo)
        } catch (_: Exception) {
            owned.forEach { it.close() }
            // Serialization exceptions include the JSON input: never propagate them.
            throw VaultFormatException()
        }
    }

    @Serializable private class StoredDocument(
        val version: Int,
        val entries: List<StoredToken>,
        val groups: List<StoredGroup>,
        val extensions: JsonObject = JsonObject(emptyMap()),
        val deletions: List<StoredDeletion> = emptyList(),
        val pendingUndo: StoredUndo? = null,
    )
    @Serializable private class StoredDeletion(val tokenId: String, val operationId: String, val deletedAtMillis: Long)
    @Serializable private class StoredUndo(val token: StoredToken, val operationId: String, val startedElapsedMillis: Long, val bootId: String)
    @Serializable private class StoredGroup(val id: String, val name: String, val order: Int = 0)
    @Serializable private class StoredToken(
        val id: String, val issuer: String, val account: String, val alias: String? = null,
        val secret: String, val algorithm: String, val digits: Int, val period: Int,
        val groupId: String? = null, val iconId: String? = null,
    )
}

