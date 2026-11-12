package com.xallor.server

import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class SyncJournalIntegrationTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun token(n: Int, alias: String? = null) = TokenEntry("GitHub", "private-journal-token-$n",
        SecretBytes(ByteArray(20) { n.toByte() }), id = id(n), accountAlias = alias)
    private val time = VaultTime(1000, 1000, "boot")
    private fun resolved(store: SyncJournalStore, lease: SyncLease, remote: SyncDocument): SyncDocument =
        store.readBase(lease).use { base -> store.readLocal().use { local -> SyncProjection.fromLocal(local, base, time).use { branch ->
            VaultMergePlan.create(base, branch, remote, time.wallMillis).use { it.resolve().use { candidates -> candidates.finish() } }
        } } }

    @Test fun `persisted unknown outcome retries exact HTTP request then CAS rebase and cancellation preserve local data`() {
        ServiceFixture(directory).use { f -> XallorServer(f.service).use { server ->
            val port = server.start()
            register(ApiClient(port), f.inbox, "journal@example.test").use { user ->
                val root = user.enrollment.vaultKey; val scope = root.scope; val access = user.session.accessToken
                val peerAccess = f.emailLogin(user.email).accessToken
                val endpoint = AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")
                AccountClient(endpoint).use { client -> AccountClient(endpoint).use { peer ->
                    val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                    val firstHead = client.syncHead(access, scope).execute()
                    val authorization = SyncAuthorize(firstHead.version.generation, firstHead.version.epoch, proof)
                    val initialHead = client.authorizeSync(access, authorization, scope).execute()
                    peer.authorizeSync(peerAccess, authorization, scope).execute()
                    val path = directory.resolve("device-journal"); val key = ByteArray(32) { 7 }
                    val committedWithoutAck = SyncJournalStore(path, key).use { store ->
                        VaultDocument(listOf(token(1))).use(store::initialize)
                        store.bind(scope)
                        val lease = store.acquire(); store.observe(lease, initialHead)
                        SyncDocument(VaultDocument()).use { remote -> resolved(store, lease, remote).use { merged ->
                            store.stage(lease, store.status().localRevision, initialHead, remote, merged, root, time)
                        } }
                        val persisted = store.pending(lease)!!
                        assertEquals(1L, client.writeSnapshot(access, persisted, scope).execute().head.version.revision)
                        // Deliberately stop before the local acknowledgement transaction, as on process death.
                        persisted
                    }
                    SyncJournalStore(path, key).use { store ->
                        var lease = store.acquire()
                        assertEquals(committedWithoutAck, store.pending(lease))
                        store.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
                        store.observe(lease, client.syncHead(access, scope).execute())
                        val recoveredReceipt = client.writeSnapshot(access, store.pending(lease)!!, scope).execute()
                        store.acknowledge(lease, recoveredReceipt)
                        assertFalse(store.status().caughtUp)
                        assertEquals(1L, client.syncHead(access, scope).execute().version.revision)
                        val downloaded = client.syncSnapshot(access, scope).execute()
                        SyncEncryption.open(downloaded, root).use { remote -> resolved(store, lease, remote).use { merged ->
                            store.stage(lease, store.status().localRevision, downloaded.head, remote, merged, root, time)
                        } }
                        val losing = store.pending(lease)!!
                        SyncDocument(VaultDocument(listOf(token(1, "peer edit"), token(3)))).use { peerDoc ->
                            peer.writeSnapshot(peerAccess, SyncEncryption.prepare(peerDoc, root, downloaded.head.version), scope).execute()
                        }
                        assertEquals("revision_conflict", assertFailsWith<AccountClientException> {
                            client.writeSnapshot(access, losing, scope).execute()
                        }.code)
                        val newer = client.syncSnapshot(access, scope).execute()
                        store.observe(lease, newer.head)
                        SyncEncryption.open(newer, root).use { remote -> resolved(store, lease, remote).use { merged ->
                            store.stage(lease, store.status().localRevision, newer.head, remote, merged, root, time, losing.operationId)
                        } }
                        val replacement = store.pending(lease)!!
                        assertNotEquals(losing.operationId, replacement.operationId)
                        val receipt = client.writeSnapshot(access, replacement, scope).execute()
                        store.setEnabled(false)
                        assertFalse(store.status().caughtUp)
                        assertFailsWith<StaleSyncWorkException> { store.acknowledge(lease, receipt) }
                        assertEquals(replacement.operationId, store.status().pendingOperation)
                        store.setEnabled(true); lease = store.acquire()
                        store.observe(lease, client.syncHead(access, scope).execute())
                        store.acknowledge(lease, client.writeSnapshot(access, store.pending(lease)!!, scope).execute())
                        assertTrue(store.status().caughtUp)
                        assertEquals(3L, store.status().baseline!!.revision)
                        store.readLocal().use { local ->
                            assertEquals(setOf(id(1), id(2), id(3)), local.entries.map { it.id }.toSet())
                            assertEquals("peer edit", local.entries.single { it.id == id(1) }.accountAlias)
                        }
                        // A server clear must quarantine already-persisted old-generation work.
                        store.updateLocal { old -> token(4).use { old.copyOwned(entries = old.entries + it) } }
                        val beforeClear = client.syncSnapshot(access, scope).execute()
                        SyncEncryption.open(beforeClear, root).use { remote -> resolved(store, lease, remote).use { merged ->
                            store.stage(lease, store.status().localRevision, beforeClear.head, remote, merged, root, time)
                        } }
                        val stale = store.pending(lease)!!
                        val cleared = client.clearSync(access, SyncClear(beforeClear.head.version, UUID.randomUUID().toString(), proof), scope).execute()
                        assertEquals(SyncObservation.RESET_REQUIRED, store.observe(lease, cleared.head))
                        assertFailsWith<StaleSyncWorkException> { store.acquire() }
                        assertEquals("sync_epoch_conflict", assertFailsWith<AccountClientException> {
                            client.writeSnapshot(access, stale, scope).execute()
                        }.code)
                        store.readLocal().use { assertEquals(4, it.entries.size) }
                        assertEquals(stale.operationId, store.status().pendingOperation)
                    }
                    key.fill(0)
                } }
            }
        } }
    }
}
