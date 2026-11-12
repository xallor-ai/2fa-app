package com.xallor.sync

import com.xallor.account.AccountVaultKey
import com.xallor.model.SecretBytes
import com.xallor.protocol.*
import com.xallor.vault.*
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.*
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A user-approved cloud action, separate from the local vault and its automatic-sync queue. */
class CloudMutation(val scope: AccountScope, val write: SyncWrite? = null, val clear: SyncClear? = null) {
    init { require((write==null)!=(clear==null)) }
    val id: String get() = write?.operationId ?: checkNotNull(clear).operationId
    override fun toString()="CloudMutation([REDACTED])"
}
class PendingCloudMutationException : IllegalStateException("Resolve the pending cloud action first")

/**
 * One encrypted pointer to an isolated, encrypted staged write or a bounded clear request.
 * A fresh inner journal per action reuses the full-size snapshot/blob limits and atomic staging.
 * Does not touch the primary local vault, run a network request or silently discard an unknown result.
 */
class CloudMutationStore(directory: Path, key: ByteArray, private val scope: AccountScope,
    beforeCommit: ()->Unit = {}) : Closeable {
    private val folder=directory.toAbsolutePath().normalize().resolve("${scope.accountId}_${scope.vaultId}")
    private val deviceKey=SecretBytes(key)
    private val manifest=EncryptedFileStore(folder.resolve("action.bin"),key,"xallor:cloud-action:v1:${scope.accountId}:${scope.vaultId}",beforeAtomicReplace=beforeCommit)
    private val guard=Any()
    private var closed=false
    private var activeJournal: SyncJournalStore?=null
    @Serializable private data class Record(val version: Int=1,val operation: String?=null,val journal: String?=null,val clear: SyncClear?=null) {
        init {
            require(version==1)
            operation?.let(::canonicalId);journal?.let(::canonicalId)
            require(if(operation==null) journal==null && clear==null else (journal==null)!=(clear==null))
            require(clear==null || clear.operationId==operation)
        }
    }
    private val json=Json { ignoreUnknownKeys=false;isLenient=false }
    private fun decode(raw: ByteArray?): Record = if(raw==null) Record() else try {
        require(raw.size<=16384)
        json.decodeFromString<Record>(Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString())
    } catch (_: Exception) { throw JournalFormatException() }
    private fun encode(record: Record)=json.encodeToString(record).toByteArray().also { require(it.size<=16384) }
    private fun <T> journal(id: String,block: (SyncJournalStore)->T): T {
        canonicalId(id)
        val db=synchronized(guard) {
            check(!closed)
            deviceKey.useBytes { SyncJournalStore(folder.resolve(id),it) }.also { activeJournal=it }
        }
        try { return block(db) }
        finally { db.close();synchronized(guard) { if(activeJournal===db) activeJournal=null } }
    }
    fun pending(): CloudMutation? = manifest.inspect { raw ->
        val record=decode(raw)
        when {
            record.operation==null -> null
            record.clear!=null -> CloudMutation(scope,clear=record.clear)
            else -> journal(checkNotNull(record.journal)) { db ->
                val request=checkNotNull(db.pending(db.acquire()))
                require(request.operationId==record.operation)
                CloudMutation(scope,write=request)
            }
        }
    }
    fun stageWrite(source: SyncSnapshot,edited: SyncDocument,root: AccountVaultKey,time: VaultTime): CloudMutation {
        require(root.scope==scope && source.head.scope==scope && source.head.enabled && !source.head.requiresConfirmation)
        var action: CloudMutation?=null
        manifest.update { raw ->
            val record=decode(raw)
            if(record.operation!=null) throw PendingCloudMutationException()
            collect(record)
            val id=UUID.randomUUID().toString()
            journal(id) { db -> SyncEncryption.open(source,root).use { remote ->
                db.initialize(remote.vault);db.bind(scope);val lease=db.acquire();db.observe(lease,source.head)
                db.acceptDownload(lease,db.status().localRevision,source.head,remote,time)
                db.updateLocal { edited.vault.copyOwned() }
                db.stage(lease,db.status().localRevision,source.head,remote,edited,root,time)
                val request=checkNotNull(db.pending(lease));action=CloudMutation(scope,write=request)
                encode(Record(operation=request.operationId,journal=id))
            } }
        }
        return checkNotNull(action)
    }
    fun stageClear(head: SyncHead,root: AccountVaultKey): CloudMutation {
        require(head.scope==scope && root.scope==scope)
        var action: CloudMutation?=null
        manifest.update { raw ->
            val record=decode(raw)
            if(record.operation!=null) throw PendingCloudMutationException()
            collect(record)
            val request=root.managementProof().use { it.useBytes { proof -> SyncClear(head.version,UUID.randomUUID().toString(),WireBytes.encode(proof)) } }
            action=CloudMutation(scope,clear=request)
            encode(Record(operation=request.operationId,clear=request))
        }
        return checkNotNull(action)
    }
    /** Only a matching confirmed receipt removes the pending request; every late/wrong ACK fails closed. */
    fun acknowledge(receipt: SyncReceipt) {
        manifest.update { raw ->
            val record=decode(raw)
            require(record.operation==receipt.operationId && receipt.head.scope==scope)
            if(record.clear!=null) {
                val expected=record.clear.expected
                require(!receipt.head.enabled && receipt.head.requiresConfirmation && receipt.head.version.generation!=expected.generation &&
                    receipt.head.version.epoch==expected.epoch+1 && receipt.head.version.revision==0L)
            } else journal(checkNotNull(record.journal)) { db ->
                val request=checkNotNull(db.pending(db.acquire()))
                require(request.operationId==receipt.operationId && receipt.head.enabled && !receipt.head.requiresConfirmation &&
                    receipt.head.version==request.expected.copy(revision=request.expected.revision+1))
            }
            encode(Record())
        }
    }
    /** Explicit user abandonment only: this does not reverse a server operation that may have committed. */
    fun discard(operationId: String) = manifest.update { raw ->
        val record=decode(raw);require(record.operation==operationId);encode(Record())
    }
    fun collectOrphans() = manifest.inspect { collect(decode(it)) }
    private fun collect(record: Record) {
        // No symlink following; only generated UUID directories inside this account's private folder.
        if (!Files.exists(folder)) return
        Files.list(folder).use { entries -> entries.filter { path ->
            val name=path.fileName.toString()
            name!=record.journal && runCatching { canonicalId(name) }.isSuccess && Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)
        }.forEach { path ->
            check(path.toAbsolutePath().normalize().parent==folder)
            Files.walk(path).use { files -> files.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        } }
    }
    override fun close() {
        synchronized(guard) { closed=true;activeJournal?.close();activeJournal=null;deviceKey.close() }
        manifest.close()
    }
    override fun toString()="CloudMutationStore([REDACTED])"
}
