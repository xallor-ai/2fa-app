package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MergeReviewStoreTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private val scope = AccountScope(id(100), id(101))
    private val key = ByteArray(32) { 3 }
    private val time = VaultTime(1000, 1000, "boot")
    private val head = SyncHead(scope, SyncVersion(id(102), 1, 1), true)
    private val later = head.copy(version = head.version.copy(revision = 2))
    private val enrollment by lazy { AccountKeys.enroll(scope, "public-review-password".toCharArray()) }
    @AfterAll fun closeKey() = enrollment.close()
    private fun token(alias: String? = null, n: Int = 1, seed: Int = n) = TokenEntry("GitHub", "private-review-$n",
        SecretBytes(ByteArray(20) { seed.toByte() }), id = id(n), accountAlias = alias)
    private fun prepare(db: SyncJournalStore): Pair<SyncLease, String> {
        VaultDocument(listOf(token())).use(db::initialize); db.bind(scope)
        val lease = db.acquire(); db.observe(lease, head)
        SyncDocument(VaultDocument(listOf(token()))).use { db.acceptDownload(lease, db.status().localRevision, head, it, time) }
        db.updateLocal { old -> token("local-private-alias").use { old.copyOwned(entries = listOf(it)) } }
        db.observe(lease, later)
        return lease to SyncDocument(VaultDocument(listOf(token("remote-private-alias")))).use {
            db.holdReview(lease, db.status().localRevision, later, it, time)
        }
    }
    private fun select(db: SyncJournalStore, lease: SyncLease, choice: MergeChoice): Long {
        db.readReview(lease)!!.use { r -> db.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to choice }) }
        db.readReview(lease)!!.use { r ->
            if (r.collisions.isNotEmpty()) db.saveReview(lease, r.id, r.revision, r.choices, r.collisions.associateWith { CollisionChoice() })
        }
        return db.readReview(lease)!!.use { it.revision }
    }

    @Test fun `reopen retains sources selections stable clone IDs and explicit confirmation before atomic queue commit`() {
        val path = directory.resolve("reopen")
        var planId = ""
        var previewIds = emptyList<String>()
        SyncJournalStore(path, key).use { db ->
            val (lease, id) = prepare(db); planId = id
            db.readReview(lease)!!.use { review ->
                assertFalse(review.ready); assertFalse(review.approved)
                assertFailsWith<IllegalStateException> { db.approveReview(lease, id, review.revision) }
                assertFailsWith<IllegalArgumentException> { review.copyCandidates() }
                review.copySide(MergeSide.LOCAL).use { assertEquals("local-private-alias", it.vault.entries.single().accountAlias) }
                review.copySide(MergeSide.REMOTE).use { assertEquals("remote-private-alias", it.vault.entries.single().accountAlias) }
                assertEquals("MergeReview([REDACTED])", review.toString())
            }
            select(db, lease, MergeChoice.BOTH)
            db.readReview(lease)!!.use { r ->
                assertTrue(r.ready); assertFalse(r.approved)
                r.copyCandidates().use { previewIds = it.entries.map { token -> token.id } }
                assertFailsWith<IllegalStateException> { db.commitReview(lease, id, r.revision, enrollment.vaultKey, time) }
            }
            assertEquals(2, previewIds.size); assertEquals(id, db.status().reviewId)
            assertFalse(db.status().caughtUp); assertNull(db.pending(lease))
            db.collectOrphans()
        }
        SyncJournalStore(path, key).use { db ->
            val lease = db.acquire()
            db.readReview(lease)!!.use { r ->
                assertEquals(planId, r.id); assertTrue(r.ready)
                r.copyCandidates().use { assertEquals(previewIds, it.entries.map { token -> token.id }) }
                assertFailsWith<StaleMergeReviewException> { db.saveReview(lease, r.id, 0, r.choices) }
                db.approveReview(lease, r.id, r.revision)
            }
            db.readReview(lease)!!.use { r -> assertTrue(r.approved); db.commitReview(lease, r.id, r.revision, enrollment.vaultKey, time) }
            assertNull(db.readReview(lease)); assertNull(db.status().reviewId)
            val upload = db.pending(lease)!!
            SyncEncryption.open(SyncSnapshot(later.copy(version = later.version.copy(revision = 3)), upload.ciphertext), enrollment.vaultKey).use {
                assertEquals(previewIds, it.vault.entries.map { token -> token.id })
                assertEquals(setOf("local-private-alias", "remote-private-alias"), it.vault.entries.map { token -> token.accountAlias }.toSet())
            }
            db.acknowledge(lease, SyncReceipt(later.copy(version = later.version.copy(revision = 3)), upload.operationId))
            assertTrue(db.status().caughtUp); assertTrue(db.collectOrphans() > 0)
        }
        Files.walk(path).use { paths -> paths.filter { Files.isRegularFile(it) }.forEach {
            val text = Files.readAllBytes(it).toString(Charsets.ISO_8859_1)
            assertFalse(text.contains("private-review")); assertFalse(text.contains("private-alias")); assertFalse(text.contains(planId))
        } }
    }

    @Test fun `local changes remote version and account lifecycle reject stale choices without deleting local data`() {
        SyncJournalStore(directory.resolve("stale"), key).use { db ->
            var (lease, planId) = prepare(db)
            db.setEnabled(false)
            assertFailsWith<StaleSyncWorkException> { db.saveReview(lease, planId, 0, emptyMap()) }
            db.setEnabled(true); lease = db.acquire()
            assertEquals(planId, db.readReview(lease)!!.use { it.id })
            db.updateLocal { old -> old.copyOwned() }
            assertNull(db.readReview(lease))
            assertFailsWith<StaleMergeReviewException> { db.approveReview(lease, planId, 0) }
            fun hold(): String = SyncDocument(VaultDocument(listOf(token("remote-private-alias")))).use {
                db.holdReview(lease, db.status().localRevision, later, it, time)
            }
            planId = hold()
            db.observe(lease, later.copy(version = later.version.copy(revision = 3)))
            assertFailsWith<StaleMergeReviewException> { db.saveReview(lease, planId, 0, emptyMap()) }
            db.readLocal().use { assertEquals("local-private-alias", it.entries.single().accountAlias) }
            db.bind(AccountScope(id(200), id(201)))
            assertNull(db.status().reviewId)
            assertFailsWith<StaleSyncWorkException> { db.readReview(lease) }
        }
    }

    @Test fun `partial field choices and duplicate survivor validation never bypass required decisions`() {
        SyncJournalStore(directory.resolve("partial"), key).use { db ->
            val (lease, planId) = prepare(db)
            db.readReview(lease)!!.use { r ->
                val collision = MergeCollision(CollisionKind.CREDENTIAL, setOf(id(1), id(2)))
                assertFailsWith<IllegalArgumentException> { db.saveReview(lease, planId, 0, mapOf(MergeKey(MergeKind.TOKEN, id(9)) to MergeChoice.LOCAL)) }
                assertFailsWith<IllegalArgumentException> { db.saveReview(lease, planId, 0, emptyMap(), mapOf(collision to CollisionChoice())) }
                db.saveReview(lease, r.id, 0, emptyMap())
            }
            db.readReview(lease)!!.use { assertFalse(it.ready); assertEquals(1L, it.revision) }
            select(db, lease, MergeChoice.BOTH)
            db.readReview(lease)!!.use { r ->
                if (r.collisions.isNotEmpty()) {
                    assertFailsWith<IllegalArgumentException> { db.saveReview(lease, r.id, r.revision, r.choices, r.collisions.associateWith { CollisionChoice(id(99)) }) }
                }
                db.approveReview(lease, r.id, r.revision)
            }
            db.readReview(lease)!!.use { r -> db.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to MergeChoice.REMOTE }) }
            db.readReview(lease)!!.use { assertFalse(it.approved); assertTrue(it.ready) }
        }
        SyncJournalStore(directory.resolve("duplicate"), key).use { db ->
            VaultDocument(listOf(token())).use(db::initialize); db.bind(scope)
            val lease = db.acquire(); db.observe(lease, head)
            SyncDocument(VaultDocument(listOf(token(n = 2, seed = 1)))).use { remote ->
                db.holdReview(lease, db.status().localRevision, head, remote, time)
            }
            db.readReview(lease)!!.use { r ->
                assertTrue(r.conflicts.isEmpty()); assertEquals(1, r.collisions.size); assertFalse(r.ready)
                db.saveReview(lease, r.id, r.revision, emptyMap(), r.collisions.associateWith { CollisionChoice(id(2)) })
            }
            db.readReview(lease)!!.use { r -> db.approveReview(lease, r.id, r.revision) }
            db.readReview(lease)!!.use { r -> db.commitReview(lease, r.id, r.revision, enrollment.vaultKey, time) }
            db.readLocal().use { assertEquals(id(2), it.entries.single().id); assertEquals(id(1), it.deletions.single().tokenId) }
        }
    }

    @Test fun `failed choice or upload commit retains previous review and no half-committed vault`() {
        var fail = false
        val path = directory.resolve("failure")
        SyncJournalStore(path, key) { if (fail) throw IOException("commit interrupted") }.use { db ->
            val (lease, planId) = prepare(db)
            db.readReview(lease)!!.use { r ->
                fail = true
                assertFailsWith<IOException> { db.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to MergeChoice.LOCAL }) }
                fail = false
            }
            db.readReview(lease)!!.use { assertEquals(0L, it.revision); assertTrue(it.choices.isEmpty()) }
            val selected = select(db, lease, MergeChoice.LOCAL)
            db.approveReview(lease, planId, selected)
            fail = true
            assertFailsWith<IOException> { db.commitReview(lease, planId, selected + 1, enrollment.vaultKey, time) }
            fail = false
            assertNull(db.pending(lease)); assertEquals(planId, db.status().reviewId)
            db.readLocal().use { assertEquals("local-private-alias", it.entries.single().accountAlias) }
        }
        SyncJournalStore(path, key).use { db ->
            val lease = db.acquire()
            db.readReview(lease)!!.use { assertTrue(it.approved); db.commitReview(lease, it.id, it.revision, enrollment.vaultKey, time) }
            assertNotNull(db.pending(lease)); assertNull(db.readReview(lease))
        }
    }

    @Test fun `existing review is reused protected against bypass and corrupted choices fail closed`() {
        val path = directory.resolve("corrupt")
        SyncJournalStore(path, key).use { db ->
            val (lease, planId) = prepare(db)
            SyncDocument(VaultDocument(listOf(token("remote-private-alias")))).use { remote ->
                assertEquals(planId, db.holdReview(lease, db.status().localRevision, later, remote, time.copy(wallMillis = 2000)))
                assertFailsWith<IllegalArgumentException> { db.acceptDownload(lease, db.status().localRevision, later, remote, time) }
                assertFailsWith<IllegalArgumentException> { db.stage(lease, db.status().localRevision, later, remote, remote, enrollment.vaultKey, time) }
            }
            val choices = EncryptedFileStore(path.resolve("state.bin"), key, "xallor:sync-journal:v1").use {
                it.inspect { raw -> JournalCodec.decode(raw!!).binding!!.review!!.choices }
            }
            val file = path.resolve("objects/${choices.id}.bin")
            val bytes = Files.readAllBytes(file); bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte(); Files.write(file, bytes)
            val manifest = Files.readAllBytes(path.resolve("state.bin"))
            assertFailsWith<JournalFormatException> { db.readReview(lease) }
            assertFailsWith<JournalFormatException> { db.saveReview(lease, planId, 0, emptyMap()) }
            assertContentEquals(manifest, Files.readAllBytes(path.resolve("state.bin")))
            db.readLocal().use { assertEquals(1, it.entries.size) }
        }
    }

    @Test fun `choices codec and metadata reject duplicate keys malformed references and invalid versions`() {
        val field = MergeKey(MergeKind.TOKEN, id(1))
        val duplicate = MergeCollision(CollisionKind.CREDENTIAL, setOf(id(1), id(2)))
        val encoded = MergeChoicesCodec.encode(mapOf(field to MergeChoice.BOTH), mapOf(duplicate to CollisionChoice(id(1))))
        assertEquals(mapOf(field to MergeChoice.BOTH) to mapOf(duplicate to CollisionChoice(id(1))), MergeChoicesCodec.decode(encoded))
        val text = encoded.toString(Charsets.UTF_8)
        val bad = listOf("{}", "private-malformed", text.dropLast(1) + ",\"version\":2}", text.dropLast(1) + ",\"unknown\":1}",
            text.replace("BOTH", "INVALID"), text.replace(id(2), id(1)), text.replace("\"keep\":\"${id(1)}\"", "\"keep\":\"${id(9)}\""),
            "{\"fields\":[{\"kind\":\"TOKEN\",\"id\":\"${id(1)}\",\"choice\":\"LOCAL\"},{\"kind\":\"TOKEN\",\"id\":\"${id(1)}\",\"choice\":\"REMOTE\"}],\"duplicates\":[]}")
        bad.forEach { assertEquals("Invalid encrypted sync journal", assertFailsWith<JournalFormatException> { MergeChoicesCodec.decode(it.toByteArray()) }.message) }
        assertFailsWith<JournalFormatException> { MergeChoicesCodec.decode(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertFailsWith<JournalFormatException> { MergeChoicesCodec.decode(ByteArray(8 * 1024 * 1024 + 1)) }
        // Extension keys have no small count cap in VaultDocument; only the encoded size is bounded.
        val manyFields = (0..30000).associate { MergeKey(MergeKind.EXTENSION, "extension-$it") to MergeChoice.LOCAL }
        assertEquals(manyFields, MergeChoicesCodec.decode(MergeChoicesCodec.encode(manyFields, emptyMap())).first)
        val snapshot = BlobRef(id(1), "ab".repeat(32), BlobKind.SNAPSHOT)
        val choiceRef = snapshot.copy(kind = BlobKind.CHOICES)
        val ref = ReviewRef(id(2), 0, 0, head.version, 1, snapshot, snapshot, snapshot, choiceRef)
        assertFailsWith<IllegalArgumentException> { ref.copy(revision = -1) }
        assertFailsWith<IllegalArgumentException> { ref.copy(choices = snapshot) }
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(3), observed = later.version, review = ref) }
        assertFailsWith<IllegalArgumentException> { JournalRecord(localRevision = 1, local = snapshot.copy(kind = BlobKind.LOCAL), binding = Binding(scope, true, id(3), observed = head.version, review = ref)) }
    }

    @Test fun `review replaces an obsolete queued operation only after explicit approval and quarantines on reset`() {
        SyncJournalStore(directory.resolve("pending"), key).use { db ->
            VaultDocument(listOf(token())).use(db::initialize); db.bind(scope)
            val lease = db.acquire(); db.observe(lease, head)
            SyncDocument(VaultDocument(listOf(token()))).use { base ->
                db.acceptDownload(lease, db.status().localRevision, head, base, time)
                db.updateLocal { old -> token("local-private-alias").use { old.copyOwned(entries = listOf(it)) } }
                SyncDocument(VaultDocument(listOf(token("local-private-alias")))).use { local ->
                    db.stage(lease, db.status().localRevision, head, base, local, enrollment.vaultKey, time)
                }
                assertFailsWith<IllegalArgumentException> { db.holdReview(lease, db.status().localRevision, head, base, time) }
            }
            val previous = db.pending(lease)!!
            db.observe(lease, later)
            SyncDocument(VaultDocument(listOf(token("remote-private-alias")))).use {
                db.holdReview(lease, db.status().localRevision, later, it, time)
            }
            assertEquals(previous, db.pending(lease))
            val version = select(db, lease, MergeChoice.LOCAL)
            val reviewId = db.status().reviewId!!
            db.approveReview(lease, reviewId, version)
            db.commitReview(lease, reviewId, version + 1, enrollment.vaultKey, time)
            val replacement = db.pending(lease)!!
            assertNotEquals(previous.operationId, replacement.operationId); assertEquals(later.version, replacement.expected)
            db.observe(lease, later.copy(version = SyncVersion(id(300), 2, 0), enabled = false, requiresConfirmation = true))
            assertFailsWith<StaleSyncWorkException> { db.commitReview(lease, reviewId, version + 1, enrollment.vaultKey, time) }
            assertEquals(replacement.operationId, db.status().pendingOperation)
        }
    }
}
