package com.xallor.sync

import com.xallor.vault.*
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path

/** Migrates the existing encrypted vault once, before allowing any normal writes. */
class LocalVaultRepository(root: Path, key: ByteArray, beforeMigrationCommit: () -> Unit = {}, beforeReadyCommit: () -> Unit = {}) : Closeable {
    private val legacyPath = root.resolve("vault.bin")
    private val legacy = EncryptedFileStore(legacyPath, key, "xallor:local:v1")
    private val storage = SyncJournalStore(root.resolve("vault-state"), key, beforeMigrationCommit)
    private val readyMarker = EncryptedFileStore(root.resolve("vault-state/ready.bin"), key, "xallor:local-migration:v1", beforeAtomicReplace = beforeReadyCommit)
    @Volatile private var closed = false
    @Volatile private var ready = false
    val journal: SyncJournalStore get() { check(ready && !closed) { "Vault is not ready" }; return storage }

    @Synchronized fun initialize() {
        check(!closed) { "Vault is locked" }
        if (ready) return
        val initialized = readyMarker.inspect { raw ->
            if (raw == null) false else { require(raw.contentEquals(byteArrayOf(1))) { "Invalid vault migration marker" }; true }
        }
        if (!initialized) storage.initialize {
            legacy.inspect { raw -> raw?.let(VaultCodec::decode) ?: VaultDocument() }
        }
        // Validate referenced data before publishing readiness or retiring the only legacy copy.
        storage.readLocal().use { }
        if (!initialized) readyMarker.update { byteArrayOf(1) }
        check(!closed) { "Vault is locked" }
        ready = true
        legacy.close()
        // Failure to remove an old encrypted copy must not redirect future reads to it.
        // The durable marker makes a subsequently missing journal an error, never a fresh vault.
        runCatching { Files.deleteIfExists(legacyPath) }
    }
    fun readLocal(): VaultDocument = journal.readLocal()
    fun readLocalWithRevision(): Pair<Long, VaultDocument> = journal.readLocalWithRevision()
    fun updateLocal(change: (VaultDocument) -> VaultDocument) = journal.updateLocal(change)
    fun tryUpdateLocal(expectedRevision: Long, change: (VaultDocument) -> VaultDocument?) = journal.tryUpdateLocal(expectedRevision,change)
    override fun close() {
        closed = true; ready = false
        storage.close(); readyMarker.close(); legacy.close()
    }
    override fun toString() = "LocalVaultRepository([REDACTED])"
}
