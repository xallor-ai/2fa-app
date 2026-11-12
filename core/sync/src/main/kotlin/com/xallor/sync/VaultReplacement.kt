package com.xallor.sync

import com.xallor.vault.VaultCodec
import com.xallor.vault.VaultDocument
import com.xallor.vault.EncryptedFileStore
import com.xallor.vault.VaultTime
import com.xallor.account.AccountLocalState
import com.xallor.account.AccountLocalCodec
import com.xallor.protocol.SyncHead
import java.io.Closeable
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest

/**
 * Stages an independently recovered, already verified document. Old encrypted data
 * and old account state are retained. Android must create/verify a new device-key
 * envelope in [directory] before commit, close all old sessions, then reload from
 * [VaultLocations.current]. This class does not bypass device authentication.
 */
class VaultReplacement private constructor(
    private val locations: VaultLocations,
    private val previous: VaultLocations.Selection?,
    private val candidate: VaultLocations.Selection,
    private val expected: ByteArray,
    private val cloud: CloudExpectation? = null,
    private val recoveryPoint: VaultLocations.RecoveryPoint? = null,
) : Closeable {
    val directory: Path get() = candidate.directory
    private val commitGate = Any()
    @Volatile private var closed = false
    @Volatile var committed = false
        private set

    /** Caller verifies that the new Android wrapper unwraps exactly [key]. */
    fun commit(key: ByteArray, verifyDeviceEnvelope: (Path) -> Unit, beforeActivate: () -> Unit = {}) {
        check(!closed && !committed) { "Replacement is closed" }
        check(Files.isRegularFile(directory.resolve("key-envelope.json"), NOFOLLOW_LINKS)) { "Missing device key envelope" }
        Files.walk(directory).use { paths -> paths.forEach { check(!Files.isSymbolicLink(it)) { "Invalid replacement file" } } }
        verifyDeviceEnvelope(directory)
        // Reopen actual ciphertext, including the migration marker, before selecting it.
        LocalVaultRepository(directory, key).use { vault ->
            vault.initialize()
            vault.readLocal().use { document ->
                val actual = digest(document)
                try { check(MessageDigest.isEqual(expected, actual)) { "Replacement data changed" } }
                finally { actual.fill(0) }
            }
            cloud?.verify(vault.journal, directory, key)
        }
        Files.walk(directory).use { paths -> paths.forEach { path ->
            check(!Files.isSymbolicLink(path)) { "Invalid replacement file" }
            if (Files.isRegularFile(path, NOFOLLOW_LINKS)) FileChannel.open(path, WRITE).use { it.force(true) }
        } }
        beforeActivate()
        val activate: (() -> Unit) -> Unit = { replace ->
            synchronized(commitGate) {
                check(!closed && !committed) { "Replacement is closed" }
                replace()
                committed = true
                expected.fill(0)
                cloud?.close()
            }
        }
        if (recoveryPoint != null) locations.activateRepair(recoveryPoint, candidate, activate)
        else locations.activate(checkNotNull(previous), candidate, activate)
    }

    override fun close() {
        synchronized(commitGate) { closed = true; expected.fill(0); cloud?.close() }
        // Do not recursively remove staged or retained data. A crash/failed cleanup
        // cannot destroy the last copy or race a committed pointer.
    }

    companion object {
        private const val ACCOUNT_CONTEXT = "xallor:account-local:v1"

        /**
         * Borrows a verified cloud preview and stages all state under the NEW device key.
         * No HTTP or old account queues are used. Caller revalidates the preview before this
         * operation, verifies the real device wrapper at commit, and closes its preview copies.
         * Subsequent remote changes are reconciled from this exact baseline by normal sync.
         */
        fun prepareCloud(locations: VaultLocations, recovered: SyncDocument, head: SyncHead,
            account: AccountLocalState, key: ByteArray,
            expectedSelection: VaultLocations.Selection? = null,
            recoveryPoint: VaultLocations.RecoveryPoint? = null): VaultReplacement {
            require(key.size == 32)
            require(head.enabled && !head.requiresConfirmation && head.version.revision > 0 && recovered.vault.entries.isNotEmpty()) {
                "No recoverable cloud snapshot"
            }
            require(account.session?.account?.scope == head.scope && account.bundle?.scope == head.scope && account.root?.scope == head.scope) {
                "Recovery account mismatch"
            }
            // Encode/validate owned inputs before allocating any replacement directory.
            val expected = digest(recovered.vault)
            var baselineDigest: ByteArray? = null
            var cloud: CloudExpectation? = null
            try {
                baselineDigest = digestBytes(SyncDocumentCodec.encode(recovered))
                cloud = CloudExpectation(head, account.syncEnabled, baselineDigest,
                    digestBytes(AccountLocalCodec.encode(account)))
                val (previous, candidate) = allocate(locations, expectedSelection, recoveryPoint)
                LocalVaultRepository(candidate.directory, key).use { vault ->
                    vault.initialize()
                    val journal = vault.journal
                    journal.bind(head.scope)
                    val lease = journal.acquire()
                    check(journal.observe(lease, head) == SyncObservation.CURRENT)
                    // The new vault is empty; installing the download retains all tombstones.
                    journal.acceptDownload(lease, journal.status().localRevision, head, recovered, VaultTime(0, 0, "recovery"))
                    if (!account.syncEnabled) journal.setEnabled(false)
                }
                EncryptedFileStore(candidate.directory.resolve("account.bin"), key, ACCOUNT_CONTEXT).use { store ->
                    store.update { AccountLocalCodec.encode(account) }
                }
                return VaultReplacement(locations, previous, candidate, expected, cloud, recoveryPoint)
            } catch (failure: Throwable) { expected.fill(0); baselineDigest?.fill(0); cloud?.close(); throw failure }
        }

        fun prepare(locations: VaultLocations, recovered: VaultDocument, key: ByteArray,
            expectedSelection: VaultLocations.Selection? = null,
            recoveryPoint: VaultLocations.RecoveryPoint? = null): VaultReplacement {
            require(key.size == 32)
            val (previous, candidate) = allocate(locations, expectedSelection, recoveryPoint)
            val expected = digest(recovered)
            try {
                LocalVaultRepository(candidate.directory, key).use { vault ->
                    vault.initialize()
                    vault.updateLocal { recovered.copyOwned() }
                }
                return VaultReplacement(locations, previous, candidate, expected, recoveryPoint = recoveryPoint)
            } catch (failure: Throwable) { expected.fill(0); throw failure }
        }

        private fun allocate(locations: VaultLocations, expected: VaultLocations.Selection?, point: VaultLocations.RecoveryPoint?)
            : Pair<VaultLocations.Selection?, VaultLocations.Selection> {
            require(expected == null || point == null) { "Ambiguous recovery selection" }
            return if (point == null) locations.allocate(expected) else null to locations.allocateRepair(point)
        }

        private fun digest(document: VaultDocument): ByteArray {
            return digestBytes(VaultCodec.encode(document))
        }

        private fun digestBytes(bytes: ByteArray): ByteArray {
            return try { MessageDigest.getInstance("SHA-256").digest(bytes) } finally { bytes.fill(0) }
        }
    }

    /** Only fingerprints survive staging; no account secret is retained by this transaction. */
    private class CloudExpectation(val head: SyncHead, val enabled: Boolean,
        val baseline: ByteArray, val account: ByteArray) : Closeable {
        fun verify(journal: SyncJournalStore, directory: Path, key: ByteArray) {
            journal.inspectRestoredBaseline(head, enabled) { document ->
                val actual = digestBytes(SyncDocumentCodec.encode(document))
                try { check(MessageDigest.isEqual(baseline, actual)) { "Recovery baseline changed" } }
                finally { actual.fill(0) }
            }
            check(Files.isRegularFile(directory.resolve("account.bin"), NOFOLLOW_LINKS)) { "Missing recovery account" }
            EncryptedFileStore(directory.resolve("account.bin"), key, ACCOUNT_CONTEXT).use { store ->
                store.inspect { raw ->
                    AccountLocalCodec.decode(checkNotNull(raw)).use { decoded ->
                        val actual = digestBytes(AccountLocalCodec.encode(decoded))
                        try { check(MessageDigest.isEqual(account, actual)) { "Recovery account changed" } }
                        finally { actual.fill(0) }
                    }
                }
            }
        }
        override fun close() { baseline.fill(0); account.fill(0) }
    }
}
