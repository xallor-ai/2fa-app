package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

/** Deliberately controlled remote for race/failure boundaries, not a service E2E substitute. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncRunnerTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private val account = AccountScope(id(100), id(101))
    private val deviceKey = ByteArray(32) { 7 }
    private val time = VaultTime(1000, 1000, "boot")
    private val enrollment by lazy { AccountKeys.enroll(account, "public-runner-password".toCharArray()) }
    @AfterAll fun closeKey() = enrollment.close()
    private fun token(n: Int = 1, alias: String? = null, seed: Int = n) = TokenEntry("GitHub", "runner-$n",
        SecretBytes(ByteArray(20) { seed.toByte() }), id = id(n), accountAlias = alias)
    private fun store(name: String = UUID.randomUUID().toString(), populated: Boolean = true) =
        SyncJournalStore(directory.resolve(name), deviceKey).also { db ->
            VaultDocument(if (populated) listOf(token()) else emptyList()).use(db::initialize); db.bind(account)
        }
    private fun runner(db: SyncJournalStore, remote: SyncRemote, clock: () -> VaultTime = { time }) =
        SyncRunner(db, enrollment.vaultKey, remote, clock)

    private inner class Remote : SyncRemote {
        var current = SyncHead(account, SyncVersion(id(102), 1, 0), false)
        var ciphertext: String? = null
        var heads = 0; var downloads = 0; var authorizations = 0
        val writes = mutableListOf<SyncWrite>()
        private val receipts = mutableMapOf<String, SyncReceipt>()
        var afterHead: () -> Unit = {}
        var beforeWrite: (SyncWrite) -> Unit = {}
        var afterWrite: () -> Unit = {}
        override fun head(): SyncHead { heads++; return current.also { afterHead() } }
        override fun snapshot(): SyncSnapshot { downloads++; return SyncSnapshot(current, ciphertext) }
        override fun authorize(request: SyncAuthorize): SyncHead {
            authorizations++; assertFalse(request.recreate)
            assertEquals(current.version.generation, request.generation)
            current = current.copy(enabled = true); return current
        }
        override fun write(request: SyncWrite): SyncReceipt {
            writes += request; beforeWrite(request)
            receipts[request.operationId]?.let { return it }
            if (request.expected != current.version) throw SyncRejectedException(SyncRejection.REVISION)
            ciphertext = request.ciphertext
            current = current.copy(version = current.version.copy(revision = current.version.revision + 1))
            val receipt = SyncReceipt(current, request.operationId)
            receipts[request.operationId] = receipt
            afterWrite(); return receipt
        }
        fun replace(vararg entries: TokenEntry) {
            SyncDocument(VaultDocument(entries.toList())).use { document ->
                val write = SyncEncryption.prepare(document, enrollment.vaultKey, current.version)
                ciphertext = write.ciphertext
                current = current.copy(enabled = true, version = current.version.copy(revision = current.version.revision + 1))
            }
        }
    }

    @Test fun `initial authorization upload new device download and caught-up check avoid redundant writes`() {
        val remote = Remote()
        store().use { db ->
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertEquals(1, remote.authorizations); assertEquals(1, remote.writes.size)
            assertTrue(db.status().caughtUp)
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertEquals(1, remote.downloads); assertEquals(1, remote.writes.size)
        }
        store(populated = false).use { db ->
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            db.readLocal().use { assertEquals(id(1), it.entries.single().id) }
            assertEquals(1, remote.writes.size)
        }
    }

    @Test fun `unknown committed outcome reopens exact request and later edit is uploaded in next round`() {
        val remote = Remote()
        remote.afterWrite = { throw IOException("lost response") }
        val request = store("reopen").use { db ->
            assertFailsWith<IOException> { runner(db, remote).run() }
            assertNotNull(db.pending(db.acquire()))
        }
        remote.afterWrite = {}
        SyncJournalStore(directory.resolve("reopen"), deviceKey).use { db ->
            db.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
            assertEquals(SyncRunResult.PROGRESS, runner(db, remote).run())
            assertEquals(request, remote.writes.last()); assertNull(db.pending(db.acquire()))
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertEquals(2L, remote.current.version.revision)
            db.readLocal().use { assertEquals(setOf(id(1), id(2)), it.entries.map { t -> t.id }.toSet()) }
        }
    }

    @Test fun `CAS rejection preserves queue then next round rebases and replaces only obsolete operation`() {
        val remote = Remote()
        remote.beforeWrite = { remote.beforeWrite = {}; remote.replace(token(2)) }
        store().use { db ->
            assertEquals(SyncRunResult.RETRY, runner(db, remote).run())
            val losing = db.pending(db.acquire())!!
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertEquals(losing, remote.writes[1])
            assertNotEquals(losing.operationId, remote.writes.last().operationId)
            db.readLocal().use { assertEquals(2, it.entries.size) }
        }
    }

    @Test fun `conflicting edits and independent duplicate credentials wait without choosing or uploading`() {
        val remote = Remote()
        store().use { db ->
            runner(db, remote).run()
            db.updateLocal { old -> token(alias = "local").use { old.copyOwned(entries = listOf(it)) } }
            remote.replace(token(alias = "remote"))
            assertEquals(SyncRunResult.NEEDS_RESOLUTION, runner(db, remote).run())
            assertNull(db.pending(db.acquire())); assertEquals(1, remote.writes.size)
            db.readLocal().use { assertEquals("local", it.entries.single().accountAlias) }
            val lease = db.acquire()
            db.readReview(lease)!!.use { r -> db.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to MergeChoice.LOCAL }) }
            val downloads = remote.downloads
            assertEquals(SyncRunResult.NEEDS_RESOLUTION, runner(db, remote).run())
            assertEquals(downloads, remote.downloads); assertEquals(1, remote.writes.size)
            db.readReview(lease)!!.use { r -> db.approveReview(lease, r.id, r.revision) }
            // The UI changes its choice after the runner reads approval but before the commit lock.
            assertEquals(SyncRunResult.RETRY, runner(db, remote) {
                db.readReview(lease)!!.use { r -> db.saveReview(lease, r.id, r.revision, r.choices) }; time
            }.run())
            assertEquals(1, remote.writes.size)
            db.readReview(lease)!!.use { r -> assertFalse(r.approved); db.approveReview(lease, r.id, r.revision) }
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertNull(db.readReview(lease)); assertEquals(2, remote.writes.size)
        }
        val duplicate = Remote().also { it.replace(token(2, seed = 1)) }
        store().use { db ->
            assertEquals(SyncRunResult.NEEDS_RESOLUTION, runner(db, duplicate).run())
            assertTrue(duplicate.writes.isEmpty())
        }
    }

    @Test fun `local edit during merge rejects stale commit and next round includes it`() {
        val remote = Remote()
        store().use { db ->
            assertEquals(SyncRunResult.RETRY, runner(db, remote) {
                db.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }; time
            }.run())
            assertTrue(remote.writes.isEmpty()); assertNull(db.pending(db.acquire()))
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            db.readLocal().use { assertEquals(2, it.entries.size) }
        }
    }

    @Test fun `off reset wrong account and late head never start or resume stale work`() {
        val remote = Remote()
        store().use { db ->
            db.setEnabled(false)
            assertEquals(SyncRunResult.DISABLED, runner(db, remote).run()); assertEquals(0, remote.heads)
            db.setEnabled(true)
            remote.afterHead = { db.setEnabled(false) }
            assertFailsWith<StaleSyncWorkException> { runner(db, remote).run() }
            assertTrue(remote.writes.isEmpty()); assertEquals(0, remote.authorizations)
            db.setEnabled(true); remote.afterHead = {}
            remote.current = remote.current.copy(requiresConfirmation = true)
            assertEquals(SyncRunResult.RESET_REQUIRED, runner(db, remote).run())
            val count = remote.heads
            assertEquals(SyncRunResult.RESET_REQUIRED, runner(db, remote).run()); assertEquals(count, remote.heads)
            db.bind(AccountScope(id(200), id(201)))
            assertFailsWith<IllegalArgumentException> { runner(db, remote).run() }
        }
    }

    @Test fun `undo waits for real window before propagating deletion`() {
        val remote = Remote()
        store().use { db ->
            runner(db, remote).run()
            db.updateLocal { DeletionHistory.delete(it, id(1), time) }
            assertEquals(SyncRunResult.WAITING_UNDO, runner(db, remote).run())
            assertEquals(1, remote.writes.size)
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote) { VaultTime(11000, 11000, "boot") }.run())
            db.readLocal().use { assertTrue(it.entries.isEmpty()); assertNull(it.pendingUndo); assertEquals(id(1), it.deletions.single().tokenId) }
        }
    }

    @Test fun `family authorization retries same request once and repeated rejection is surfaced`() {
        val remote = Remote().also { it.current = it.current.copy(enabled = true) }
        remote.beforeWrite = { remote.beforeWrite = {}; throw SyncRejectedException(SyncRejection.AUTHORIZATION) }
        store().use { db ->
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, remote).run())
            assertEquals(1, remote.authorizations); assertEquals(remote.writes[0], remote.writes[1])
            db.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
            remote.beforeWrite = { throw SyncRejectedException(SyncRejection.AUTHORIZATION) }
            assertEquals(SyncRejection.AUTHORIZATION, assertFailsWith<SyncRejectedException> { runner(db, remote).run() }.reason)
            assertNotNull(db.pending(db.acquire()))
        }
    }

    @Test fun `reset between head and write quarantines queue and cancellation rejects late receipt`() {
        val remote = Remote()
        remote.beforeWrite = {
            remote.current = remote.current.copy(version = SyncVersion(id(300), 2, 0), enabled = false, requiresConfirmation = true)
            throw SyncRejectedException(SyncRejection.RESET)
        }
        store().use { db ->
            assertEquals(SyncRunResult.RESET_REQUIRED, runner(db, remote).run())
            assertNotNull(db.status().pendingOperation); db.readLocal().use { assertEquals(1, it.entries.size) }
        }
        val late = Remote()
        store().use { db ->
            late.afterWrite = { db.setEnabled(false) }
            assertFailsWith<StaleSyncWorkException> { runner(db, late).run() }
            assertNotNull(db.status().pendingOperation)
            db.setEnabled(true); late.afterWrite = {}
            assertEquals(SyncRunResult.UP_TO_DATE, runner(db, late).run())
        }
    }
}
