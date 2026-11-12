package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncJournalStoreTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private val scope = AccountScope(id(100), id(101))
    private val version = SyncVersion(id(102), 1, 0)
    private val head = SyncHead(scope, version, true)
    private val key = ByteArray(32) { 1 }
    private val time = VaultTime(1000, 1000, "boot")
    private val enrollment by lazy {
        val password = "public-journal-test".toCharArray()
        try { AccountKeys.enroll(scope, password) } finally { password.fill('\u0000') }
    }
    @AfterAll fun cleanKey() { enrollment.close() }
    private fun token(n: Int = 1, alias: String? = null) = TokenEntry("GitHub", "private-journal-$n",
        SecretBytes(ByteArray(20) { n.toByte() }), id = id(n), accountAlias = alias)
    private fun initialize(store: SyncJournalStore, withToken: Boolean = true): SyncLease {
        VaultDocument(if (withToken) listOf(token()) else emptyList()).use(store::initialize)
        store.bind(scope)
        return store.acquire().also { assertEquals(SyncObservation.CURRENT, store.observe(it, head)) }
    }
    private fun enqueue(store: SyncJournalStore, lease: SyncLease): SyncWrite {
        SyncDocument(VaultDocument()).use { remote -> store.readLocal().use { local ->
            SyncProjection.fromLocal(local, remote, time).use { merged ->
                store.stage(lease, store.status().localRevision, head, remote, merged, enrollment.vaultKey, time)
            }
        } }
        return assertNotNull(store.pending(lease))
    }
    private fun receipt(write: SyncWrite) = SyncReceipt(head.copy(version = write.expected.copy(revision = write.expected.revision + 1)), write.operationId)

    @Test fun `exact pending request survives reopen and acknowledgement cannot erase later edits or lower observed revision`() {
        val path = directory.resolve("queue")
        val write = SyncJournalStore(path, key).use { store ->
            val lease = initialize(store)
            enqueue(store, lease).also {
                store.updateLocal { old -> token(alias = "later-edit").use { old.copyOwned(entries = listOf(it)) } }
                store.observe(lease, head.copy(version = version.copy(revision = 5)))
            }
        }
        SyncJournalStore(path, key).use { store ->
            val lease = store.acquire()
            assertEquals(write, store.pending(lease))
            val revision = store.status().localRevision
            store.acknowledge(lease, receipt(write))
            assertNull(store.pending(lease)); assertEquals(revision, store.status().localRevision)
            assertEquals(5L, store.status().observed!!.revision); assertEquals(1L, store.status().baseline!!.revision)
            assertFalse(store.status().caughtUp)
            store.readBase(lease).use { assertNull(it.vault.entries.single().accountAlias) }
            store.readLocal().use { assertEquals("later-edit", it.entries.single().accountAlias) }
            assertFailsWith<StaleSyncWorkException> { store.acknowledge(lease, receipt(write)) }
            assertEquals("JournalStatus([REDACTED])", store.status().toString())
            assertEquals("SyncJournalStore([REDACTED])", store.toString())
        }
        Files.walk(path).use { paths -> paths.filter { Files.isRegularFile(it) }.forEach {
            val raw = Files.readAllBytes(it).toString(Charsets.ISO_8859_1)
            assertFalse(raw.contains("private-journal")); assertFalse(raw.contains("later-edit")); assertFalse(raw.contains(write.operationId))
        } }
    }

    @Test fun `off logout and account switching revoke work but preserve local data`() {
        SyncJournalStore(directory.resolve("cancel"), key).use { store ->
            val first = initialize(store); val pending = enqueue(store, first)
            store.setEnabled(false)
            assertEquals(pending.operationId, store.status().pendingOperation)
            assertFailsWith<StaleSyncWorkException> { store.acquire() }
            assertFailsWith<StaleSyncWorkException> { store.pending(first) }
            assertFailsWith<StaleSyncWorkException> { store.observe(first, head) }
            store.setEnabled(true)
            val fresh = store.acquire()
            assertNotEquals(first.taskId, fresh.taskId); assertEquals(pending, store.pending(fresh))
            assertFailsWith<StaleSyncWorkException> { store.acknowledge(first, receipt(pending)) }
            store.bind(scope)
            assertFailsWith<StaleSyncWorkException> { store.readBase(fresh) }
            assertEquals(pending, store.pending(store.acquire()))
            store.bind(AccountScope(id(200), id(201)))
            assertNull(store.pending(store.acquire())); assertNull(store.status().baseline)
            store.readLocal().use { assertEquals(id(1), it.entries.single().id) }
            store.unbind()
            assertNull(store.status().scope)
            assertFailsWith<StaleSyncWorkException> { store.acquire() }
            assertFailsWith<StaleSyncWorkException> { store.setEnabled(true) }
            assertFailsWith<StaleSyncWorkException> { store.confirmReset(head) }
        }
    }

    @Test fun `clear restore and rollback gate retries until explicit authorized confirmation`() {
        SyncJournalStore(directory.resolve("reset"), key).use { store ->
            val lease = initialize(store); val pending = enqueue(store, lease)
            val target = head.copy(version = SyncVersion(id(103), 2, 0), enabled = false, requiresConfirmation = true)
            assertEquals(SyncObservation.RESET_REQUIRED, store.observe(lease, target))
            assertEquals(version, store.status().observed); assertEquals(target.version, store.status().resetTarget)
            assertEquals(pending.operationId, store.status().pendingOperation)
            assertFailsWith<StaleSyncWorkException> { store.acquire() }
            assertFailsWith<StaleSyncWorkException> { store.acknowledge(lease, receipt(pending)) }
            assertFailsWith<IllegalArgumentException> { store.confirmReset(target) }
            assertFailsWith<IllegalArgumentException> { store.confirmReset(head) }
            store.confirmReset(target.copy(enabled = true, requiresConfirmation = false))
            val newLease = store.acquire()
            assertNull(store.pending(newLease)); assertNull(store.status().baseline)
            store.readBase(newLease).use { assertTrue(it.vault.entries.isEmpty()) }
            store.readLocal().use { assertEquals(id(1), it.entries.single().id) }
            store.observe(newLease, target.copy(enabled = true, requiresConfirmation = false, version = target.version.copy(revision = 8)))
            assertEquals(SyncObservation.RESET_REQUIRED, store.observe(newLease, target.copy(enabled = true, requiresConfirmation = false, version = target.version.copy(revision = 7))))
            assertEquals(8L, store.status().observed!!.revision)
        }
        SyncJournalStore(directory.resolve("initial-reset"), key).use { store ->
            VaultDocument().use(store::initialize); store.bind(scope)
            assertEquals(SyncObservation.RESET_REQUIRED, store.observe(store.acquire(), head.copy(enabled = false, requiresConfirmation = true)))
        }
    }

    @Test fun `unknown outcome cannot change operation until a newer remote revision is downloaded`() {
        SyncJournalStore(directory.resolve("replace"), key).use { store ->
            val lease = initialize(store); val pending = enqueue(store, lease)
            SyncDocument(VaultDocument()).use { empty -> store.readLocal().use { local -> SyncDocument(local.copyOwned()).use { merged ->
                assertFailsWith<IllegalArgumentException> { store.stage(lease, store.status().localRevision, head, empty, merged, enrollment.vaultKey, time) }
                assertFailsWith<IllegalArgumentException> { store.stage(lease, store.status().localRevision, head, empty, merged, enrollment.vaultKey, time, pending.operationId) }
                val later = head.copy(version = version.copy(revision = 2))
                store.observe(lease, later)
                assertFailsWith<IllegalArgumentException> { store.stage(lease, store.status().localRevision, head, empty, merged, enrollment.vaultKey, time, pending.operationId) }
                // This models a conflicting committed write with the same token; original in-flight CAS is now obsolete.
                store.stage(lease, store.status().localRevision, later, merged, merged, enrollment.vaultKey, time, pending.operationId)
                val replacement = store.pending(lease)!!
                assertNotEquals(pending.operationId, replacement.operationId)
                assertEquals(2L, replacement.expected.revision)
                assertFailsWith<IllegalArgumentException> { store.acknowledge(lease, receipt(pending)) }
                store.acknowledge(lease, receipt(replacement))
            } } }
        }
    }

    @Test fun `stale local revision wrong identities invalid receipts and held undo reject without publishing`() {
        SyncJournalStore(directory.resolve("validation"), key).use { store ->
            val lease = initialize(store)
            assertFailsWith<IllegalArgumentException> { store.observe(lease, head.copy(scope = AccountScope(id(400), id(401)))) }
            SyncDocument(VaultDocument()).use { empty -> store.readLocal().use { local -> SyncDocument(local.copyOwned()).use { merged ->
                store.updateLocal { it.copyOwned() }
                assertFailsWith<LocalRevisionException> { store.stage(lease, 0, head, empty, merged, enrollment.vaultKey, time) }
                assertFailsWith<IllegalArgumentException> { store.stage(lease.copy(scope = AccountScope(id(400), id(401))), 1, head, empty, merged, enrollment.vaultKey, time) }
                store.stage(lease, 1, head, empty, merged, enrollment.vaultKey, time)
            } } }
            val pending = store.pending(lease)!!
            val receipt = receipt(pending)
            for (bad in listOf(receipt.copy(operationId = id(9)), receipt.copy(head = receipt.head.copy(enabled = false)),
                receipt.copy(head = receipt.head.copy(version = version.copy(revision = 99))),
                receipt.copy(head = receipt.head.copy(scope = AccountScope(id(400), id(401)))))) {
                assertFailsWith<IllegalArgumentException> { store.acknowledge(lease, bad) }
                assertEquals(pending, store.pending(lease))
            }
            store.acknowledge(lease, receipt)
            store.updateLocal { DeletionHistory.delete(it, id(1), time) }
            store.readBase(lease).use { remote ->
                assertFailsWith<UndoPendingException> { store.acceptDownload(lease, store.status().localRevision, receipt.head, remote, time) }
            }
            store.readLocal().use { assertNotNull(it.pendingUndo) }
        }
    }

    @Test fun `download local document and baseline commit together while invalid history never erases local additions`() {
        SyncJournalStore(directory.resolve("download"), key).use { store ->
            val lease = initialize(store, false)
            SyncDocument(VaultDocument(listOf(token()))).use { remote ->
                assertFailsWith<IllegalArgumentException> { store.acceptDownload(lease, 0, head, remote, time) }
                val downloaded = head.copy(version = version.copy(revision = 1))
                store.observe(lease, downloaded)
                store.acceptDownload(lease, 0, downloaded, remote, time)
                store.readLocal().use { assertEquals(1, it.entries.size) }
                store.readBase(lease).use { assertEquals(1, it.vault.entries.size) }
                store.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
                val revision = store.status().localRevision
                assertFailsWith<MergeInputException> { store.acceptDownload(lease, revision, downloaded, remote, time) }
                assertEquals(revision, store.status().localRevision)
                store.readLocal().use { assertEquals(2, it.entries.size) }
            }
        }
    }

    @Test fun `download fast path cannot overwrite unsynced labels icons or conflicting edits`() {
        SyncJournalStore(directory.resolve("fast-forward"), key).use { store ->
            val lease = initialize(store, false)
            val downloaded = head.copy(version = version.copy(revision = 1))
            store.observe(lease, downloaded)
            SyncDocument(VaultDocument(listOf(token()))).use { remote ->
                store.acceptDownload(lease, 0, downloaded, remote, time)
                store.updateLocal { old -> token(alias = "keep my edit").use { old.copyOwned(entries = listOf(it)) } }
                val revision = store.status().localRevision
                assertFailsWith<UnmergedLocalChangesException> { store.acceptDownload(lease, revision, downloaded, remote, time) }
                SyncDocument(VaultDocument(listOf(token(alias = "peer edit")))).use { conflicting ->
                    assertFailsWith<UnmergedLocalChangesException> { store.acceptDownload(lease, revision, downloaded, conflicting, time) }
                }
                store.readLocal().use { assertEquals("keep my edit", it.entries.single().accountAlias) }
                assertEquals(revision, store.status().localRevision)
                assertFalse(store.status().caughtUp)
            }
        }
    }

    @Test fun `failed atomic manifest replacement leaves old local baseline and pending together and garbage is collectible`() {
        val path = directory.resolve("failed-commit")
        var fail = false
        SyncJournalStore(path, key) { if (fail) throw IOException("test failure") }.use { store ->
            val lease = initialize(store); val first = enqueue(store, lease)
            val revision = store.status().localRevision
            fail = true
            assertFailsWith<IOException> { store.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } } }
            assertEquals(revision, store.status().localRevision); assertEquals(first, store.pending(lease))
            store.readLocal().use { assertEquals(listOf(id(1)), it.entries.map { it.id }) }
            fail = false
            val stray = path.resolve("objects/not-owned.bin"); Files.write(stray, byteArrayOf(1))
            assertTrue(store.collectOrphans() >= 1); assertTrue(Files.exists(stray))
            assertEquals(0, store.collectOrphans())
            store.acknowledge(lease, receipt(first))
            assertTrue(store.status().caughtUp)
        }
        SyncJournalStore(path, key).use { store -> assertEquals(1L, store.status().baseline!!.revision); assertNull(store.pending(store.acquire())) }
    }

    @Test fun `lock wins over a prepared but not published commit and returns without waiting for IO`() {
        val path = directory.resolve("locked")
        var block = false
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val store = SyncJournalStore(path, key) { if (block) { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) } }
        initialize(store)
        val executor = Executors.newSingleThreadExecutor()
        try {
            block = true
            val future = executor.submit<Unit> { store.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } } }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            store.close(); release.countDown()
            assertFailsWith<java.util.concurrent.ExecutionException> { future.get(10, TimeUnit.SECONDS) }
            assertFailsWith<IllegalStateException> { store.readLocal() }
        } finally { release.countDown(); store.close(); executor.shutdownNow() }
        SyncJournalStore(path, key).use { reopened -> reopened.readLocal().use { assertEquals(listOf(id(1)), it.entries.map { it.id }) } }
    }

    @Test fun `missing corrupt and substituted data fails closed and initialization never overwrites existing state`() {
        val path = directory.resolve("corrupt")
        SyncJournalStore(path, key).use { store ->
            assertFailsWith<JournalFormatException> { store.status() }
            initialize(store)
            VaultDocument().use(store::initialize)
            store.readLocal().use { assertEquals(1, it.entries.size) }
            val record = Files.readAllBytes(path.resolve("state.bin"))
            val file = Files.list(path.resolve("objects")).use { it.filter { p -> p.toString().endsWith(".bin") }.findFirst().orElseThrow() }
            val good = Files.readAllBytes(file)
            Files.write(file, good.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            assertFailsWith<JournalFormatException> { store.readLocal() }
            assertContentEquals(record, Files.readAllBytes(path.resolve("state.bin")))
            Files.write(file, byteArrayOf(1))
            assertFailsWith<JournalFormatException> { store.readLocal() }
            Files.delete(file)
            assertFailsWith<JournalFormatException> { store.readLocal() }
            Files.write(path.resolve("state.bin"), record.also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            assertFails { VaultDocument().use(store::initialize) }
            assertContentEquals(record, Files.readAllBytes(path.resolve("state.bin")))
        }
    }

    @Test fun `abrupt independent process exits preserve atomic records and pending requests`() {
        val path = directory.resolve("crash")
        val pending = SyncJournalStore(path, key).use { store -> enqueue(store, initialize(store)) }
        assertEquals(23, runProcess(path, "before"))
        SyncJournalStore(path, key).use { store ->
            assertEquals(pending, store.pending(store.acquire()))
            store.readLocal().use { assertNull(it.entries.single().accountAlias) }
            assertTrue(store.collectOrphans() >= 2)
        }
        assertEquals(24, runProcess(path, "after"))
        SyncJournalStore(path, key).use { store ->
            assertEquals(pending, store.pending(store.acquire()))
            store.readLocal().use { assertEquals("child-process", it.entries.single().accountAlias) }
            store.acknowledge(store.acquire(), receipt(pending))
            store.readLocal().use { assertEquals("child-process", it.entries.single().accountAlias) }
        }
    }

    @Test fun `independent processes serialize local commits with no lost updates`() {
        val path = directory.resolve("process-writers")
        SyncJournalStore(path, key).use { initialize(it, false) }
        val left = startProcess(path, "append"); val right = startProcess(path, "append")
        try {
            for (process in listOf(left, right)) { assertTrue(process.waitFor(30, TimeUnit.SECONDS)); assertEquals(0, process.exitValue()) }
        } finally { listOf(left, right).forEach { if (it.isAlive) it.destroyForcibly().waitFor(10, TimeUnit.SECONDS) } }
        SyncJournalStore(path, key).use { store ->
            assertEquals(40L, store.status().localRevision)
            store.readLocal().use { assertEquals(40, it.entries.map { entry -> entry.id }.toSet().size) }
        }
    }

    @Test fun `combined state larger than eight MiB uses separately bounded encrypted objects`() {
        val path = directory.resolve("large")
        SyncJournalStore(path, key).use { store ->
            val lease = initialize(store, false)
            val extensions = kotlinx.serialization.json.buildJsonObject {
                put("large", kotlinx.serialization.json.JsonPrimitive("a".repeat(4_300_000)))
            }
            store.updateLocal { it.copyOwned(extensions = extensions) }
            val queued = enqueue(store, lease)
            assertTrue(queued.ciphertext.length > 4_300_000)
            val total = Files.list(path.resolve("objects")).use { it.mapToLong { file -> Files.size(file) }.sum() }
            assertTrue(total > 8 * 1024 * 1024)
            assertTrue(Files.size(path.resolve("state.bin")) < 16384)
        }
        SyncJournalStore(path, key).use { reopened ->
            val lease = reopened.acquire()
            val pending = reopened.pending(lease)!!
            SyncEncryption.open(SyncSnapshot(receipt(pending).head, pending.ciphertext), enrollment.vaultKey).use {
                assertEquals(4_300_000, it.vault.extensions["large"]!!.toString().length - 2)
            }
            reopened.acknowledge(lease, receipt(pending))
            assertTrue(reopened.status().caughtUp)
        }
    }

    private fun startProcess(path: Path, mode: String): Process {
        val java = Path.of(System.getProperty("java.home"), "bin", if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        return ProcessBuilder(java.toString(), "-Xmx128m", "-cp", System.getProperty("xallor.sync.testClasspath"),
            "com.xallor.sync.JournalProcessProbe", path.toString(), mode).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }
    private fun runProcess(path: Path, mode: String): Int {
        val process = startProcess(path, mode)
        return try { assertTrue(process.waitFor(30, TimeUnit.SECONDS)); process.exitValue() }
        finally { if (process.isAlive) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS) }
    }
}

/** Dedicated child process; public fixed test key only, never used by the production application. */
object JournalProcessProbe {
    @JvmStatic fun main(args: Array<String>) {
        SyncJournalStore(Path.of(args[0]), ByteArray(32) { 1 }) {
            if (args[1] == "before") Runtime.getRuntime().halt(23)
        }.use { store ->
            if (args[1] == "append") repeat(20) {
                store.updateLocal { old -> TokenEntry("Test", "process", SecretBytes(ByteArray(20) { 3 })).use { old.copyOwned(entries = old.entries + it) } }
            } else {
                store.updateLocal { old ->
                    val entry = old.entries.single()
                    entry.secret.useBytes { raw -> TokenEntry(entry.issuer, entry.accountLabel, SecretBytes(raw), entry.parameters,
                        entry.id, "child-process", entry.groupId, entry.iconId).use { old.copyOwned(entries = listOf(it)) } }
                }
                Runtime.getRuntime().halt(24)
            }
        }
    }
}
