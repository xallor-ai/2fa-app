package com.xallor.server

import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

/** Real HTTP + SQLite + AEAD + two independent encrypted files; not Android auto-sync E2E. */
class SyncMergeIntegrationTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun token(n: Int, alias: String? = null, group: String? = null) = TokenEntry("GitHub", "private-sync-token-$n",
        SecretBytes(ByteArray(20) { n.toByte() }), id = id(n), accountAlias = alias, groupId = group)
    private fun save(store: EncryptedFileStore, document: VaultDocument) = store.update { VaultCodec.encode(document) }
    private fun load(store: EncryptedFileStore): VaultDocument {
        val raw = store.read()!!
        return try { VaultCodec.decode(raw) } finally { raw.fill(0) }
    }
    private fun merge(b: SyncDocument, l: SyncDocument, r: SyncDocument): SyncDocument =
        VaultMergePlan.create(b, l, r, 1000).use { it.resolve().use { c -> c.finish() } }
    private fun casRejected(action: () -> Unit) = assertEquals("revision_conflict", assertFailsWith<AccountClientException>(block = action).code)

    @Test fun `offline clients merge real encrypted snapshots and a stale device cannot revive deleted identity`() {
        ServiceFixture(directory).use { f -> XallorServer(f.service).use { server ->
            val port = server.start()
            register(ApiClient(port), f.inbox, "merge@example.test").use { user ->
                val scope = user.session.account.scope
                val firstSession = user.session.accessToken
                val secondSession = f.emailLogin(user.email).accessToken
                val endpoint = AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")
                AccountClient(endpoint).use { first -> AccountClient(endpoint).use { second ->
                    val root = user.enrollment.vaultKey
                    val empty = first.syncHead(firstSession, scope).execute()
                    val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                    val authorize = SyncAuthorize(empty.version.generation, empty.version.epoch, proof)
                    var head = first.authorizeSync(firstSession, authorize, scope).execute()
                    second.authorizeSync(secondSession, authorize, scope).execute()
                    val group = TokenGroup(id(20), "Work")
                    SyncDocument(VaultDocument(listOf(token(1, group = group.id)), listOf(group))).use { base ->
                        head = first.writeSnapshot(firstSession, SyncEncryption.prepare(base, root, head.version), scope).execute().head
                        val commonVersion = head.version
                        val leftPath = directory.resolve("left.bin"); val rightPath = directory.resolve("right.bin")
                        val leftKey = ByteArray(32) { 1 }; val rightKey = ByteArray(32) { 2 }
                        EncryptedFileStore(leftPath, leftKey, "sync-test:left").use { leftStore ->
                            EncryptedFileStore(rightPath, rightKey, "sync-test:right").use { rightStore ->
                                VaultDocument(listOf(token(1, alias = "left-edited", group = group.id), token(2)), listOf(group)).use { save(leftStore, it) }
                                VaultDocument(listOf(token(1, group = group.id), token(3)), listOf(group.copy(name = "Remote work"))).use { save(rightStore, it) }
                                load(leftStore).use { local -> SyncProjection.fromLocal(local, base, VaultTime(100, 100, "boot")).use { branch ->
                                    head = first.writeSnapshot(firstSession, SyncEncryption.prepare(branch, root, commonVersion), scope).execute().head
                                } }
                                load(rightStore).use { local -> SyncProjection.fromLocal(local, base, VaultTime(100, 100, "boot")).use { branch ->
                                    casRejected { second.writeSnapshot(secondSession, SyncEncryption.prepare(branch, root, commonVersion), scope).execute() }
                                    val latest = second.syncSnapshot(secondSession, scope).execute()
                                    SyncEncryption.open(latest, root).use { remote -> merge(base, branch, remote).use { merged ->
                                        assertEquals(setOf(id(1), id(2), id(3)), merged.vault.entries.map { it.id }.toSet())
                                        assertEquals("left-edited", merged.vault.entries.single { it.id == id(1) }.accountAlias)
                                        assertEquals("Remote work", merged.vault.groups.single().name)
                                        val pending = SyncEncryption.prepare(merged, root, latest.head.version)
                                        val receipt = second.writeSnapshot(secondSession, pending, scope).execute()
                                        assertEquals(receipt, second.writeSnapshot(secondSession, pending, scope).execute())
                                        head = receipt.head
                                        save(rightStore, merged.vault); save(leftStore, merged.vault)
                                        val convergedVersion = head.version
                                        val deletionTime = VaultTime(1000, 1000, "boot")
                                        DeletionHistory.delete(merged.vault, id(1), deletionTime).use { deleted ->
                                            save(leftStore, deleted)
                                            assertFailsWith<UndoPendingException> { SyncProjection.fromLocal(deleted, merged, deletionTime) }
                                            SyncProjection.fromLocal(deleted, merged, deletionTime.copy(elapsedMillis = 11000)).use { ready ->
                                                head = first.writeSnapshot(firstSession, SyncEncryption.prepare(ready, root, head.version), scope).execute().head
                                            }
                                        }
                                        // Peer edited the same token and deleted its group while offline.
                                        VaultDocument(listOf(token(1, alias = "offline edit"), token(2), token(3))).use { peerLocal ->
                                            save(rightStore, peerLocal)
                                            SyncProjection.fromLocal(peerLocal, merged, deletionTime).use { offline ->
                                                casRejected { second.writeSnapshot(secondSession, SyncEncryption.prepare(offline, root, convergedVersion), scope).execute() }
                                                val deletedRemote = second.syncSnapshot(secondSession, scope).execute()
                                                SyncEncryption.open(deletedRemote, root).use { incoming ->
                                                    VaultMergePlan.create(merged, offline, incoming, 12000).use { plan ->
                                                        val conflict = plan.conflicts.single()
                                                        assertEquals(MergeKind.TOKEN, conflict.key.kind)
                                                        plan.resolve(mapOf(conflict.key to MergeChoice.LOCAL)).use { c -> c.finish().use { resolved ->
                                                            val kept = resolved.vault.entries.single { it.accountAlias == "offline edit" }
                                                            assertNotEquals(id(1), kept.id)
                                                            assertTrue(resolved.vault.groups.isEmpty()); assertNull(kept.groupId)
                                                            assertEquals(setOf(id(20)), resolved.deletedGroups)
                                                            head = second.writeSnapshot(secondSession, SyncEncryption.prepare(resolved, root, deletedRemote.head.version), scope).execute().head
                                                            save(rightStore, resolved.vault)
                                                            // A third, unchanged copy at revision 3 must reconcile instead of overwriting revision 5.
                                                            casRejected { first.writeSnapshot(firstSession, SyncEncryption.prepare(merged, root, convergedVersion), scope).execute() }
                                                            merge(merged, merged, resolved).use { reconciled ->
                                                                assertFalse(reconciled.vault.entries.any { it.id == id(1) })
                                                                assertEquals(resolved.vault.entries.map { it.id }, reconciled.vault.entries.map { it.id })
                                                                save(leftStore, reconciled.vault)
                                                            }
                                                        } }
                                                    }
                                                }
                                            }
                                        }
                                    } }
                                } }
                            }
                        }
                        assertEquals(5L, head.version.revision)
                        user.enrollment.recoveryKey.unlock(user.enrollment.bundle).use { restoredKey ->
                            SyncEncryption.open(first.syncSnapshot(firstSession, scope).execute(), restoredKey).use { restored ->
                                EncryptedFileStore(leftPath, leftKey, "sync-test:left").use { leftStore ->
                                    EncryptedFileStore(rightPath, rightKey, "sync-test:right").use { rightStore ->
                                        load(leftStore).use { left -> load(rightStore).use { right ->
                                            assertEquals(restored.vault.entries.map { it.id }, left.entries.map { it.id })
                                            assertContentEquals(VaultCodec.encode(left), VaultCodec.encode(right))
                                            assertEquals(listOf(id(1)), left.deletions.map { it.tokenId })
                                        } }
                                    }
                                }
                            }
                        }
                        for (file in listOf(leftPath, rightPath, f.database)) {
                            val bytes = Files.readAllBytes(file).toString(Charsets.ISO_8859_1)
                            assertFalse(bytes.contains("private-sync-token")); assertFalse(bytes.contains("offline edit"))
                        }
                        leftKey.fill(0); rightKey.fill(0)
                    }
                } }
            }
        } }
    }
}
