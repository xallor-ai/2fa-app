package com.xallor.sync

import com.xallor.vault.*
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Owns the vault. Group tombstones are sync metadata, never local undo secrets. */
class SyncDocument(val vault: VaultDocument, val deletedGroups: Set<String> = emptySet()) : Closeable {
    init {
        require(vault.pendingUndo == null) { "Undo snapshots cannot be synchronized" }
        require(deletedGroups.size <= 10000) { "Group history limit exceeded" }
        deletedGroups.forEach { UUID.fromString(it) }
        require(vault.groups.none { it.id in deletedGroups }) { "Deleted group is live" }
    }
    fun copyOwned(): SyncDocument {
        val copy = vault.copyOwned()
        return try { SyncDocument(copy, deletedGroups.toSet()) } catch (e: Exception) { copy.close(); throw e }
    }
    override fun close() = vault.close()
    override fun toString() = "SyncDocument([REDACTED])"
}

class UndoPendingException : IllegalStateException("Wait for the local undo window")
class SyncFormatException : IllegalArgumentException("Invalid sync document")

object SyncProjection {
    /** Hold the whole batch: omitting only a held tombstone would look like an unmarked deletion. */
    fun fromLocal(local: VaultDocument, base: SyncDocument, time: VaultTime): SyncDocument {
        if (local.pendingUndo?.remainingMillis(time)?.let { it > 0 } == true) throw UndoPendingException()
        val liveGroups = local.groups.map { it.id }.toSet()
        val deleted = base.deletedGroups + base.vault.groups.map { it.id }.filterNot { it in liveGroups }
        val copy = local.copyOwned(pendingUndo = null,extensions=ProfileMetadata.keep(local.extensions,local.entries.map { it.id }.toSet()))
        return try { SyncDocument(copy, deleted).also { requireHistory(base, it) } }
            catch (e: Exception) { copy.close(); throw e }
    }
}

/** Separate versioned wire format: local vault and portable backup formats stay compatible. */
object SyncDocumentCodec {
    private const val LIMIT = 8 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = false; isLenient = false }
    @Serializable private class Stored(val version: Int, val vault: JsonObject, val deletedGroups: List<String>)

    fun encode(document: SyncDocument): ByteArray {
        val raw = VaultCodec.encode(document.vault)
        try {
            return json.encodeToString(Stored(1, json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject,
                document.deletedGroups.sorted())).toByteArray(Charsets.UTF_8).also {
                if (it.size > LIMIT) { it.fill(0); throw SyncFormatException() }
            }
        } finally { raw.fill(0) }
    }

    fun decode(bytes: ByteArray): SyncDocument {
        var owned: VaultDocument? = null
        try {
            require(bytes.size <= LIMIT)
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            val dto = json.decodeFromString<Stored>(text)
            require(dto.version == 1 && dto.deletedGroups.size <= 10000 && dto.deletedGroups.distinct().size == dto.deletedGroups.size)
            val raw = dto.vault.toString().toByteArray(Charsets.UTF_8)
            owned = try { VaultCodec.decode(raw) } finally { raw.fill(0) }
            return SyncDocument(owned, dto.deletedGroups.toSet())
        } catch (_: Exception) {
            owned?.close()
            throw SyncFormatException() // Parser exceptions may contain secrets; never propagate them.
        }
    }
}
