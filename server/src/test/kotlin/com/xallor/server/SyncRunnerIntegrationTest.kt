package com.xallor.server

import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class SyncRunnerIntegrationTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun token(n: Int, alias: String? = null) = TokenEntry("GitHub", "runner-integration-$n", SecretBytes(ByteArray(20) { n.toByte() }), id = id(n), accountAlias = alias)
    private val time = VaultTime(1000, 1000, "boot")

    @Test fun `durable keep-both conflict survives reopen and uploads only after approval then peer converges`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { server ->
            val port = server.start()
            register(ApiClient(port), fixture.inbox, "review@example.test").use { user ->
                val root = user.enrollment.vaultKey
                val scope = root.scope
                val peerSession = fixture.emailLogin(user.email)
                AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { client ->
                    val remoteA = AccountSyncRemote(client, scope, { user.session.accessToken })
                    val remoteB = AccountSyncRemote(client, scope, { peerSession.accessToken })
                    val pathA = directory.resolve("review-a"); val keyA = ByteArray(32) { 9 }
                    SyncJournalStore(directory.resolve("review-b"), ByteArray(32) { 10 }).use { b ->
                        VaultDocument().use(b::initialize); b.bind(scope)
                        val runnerB = SyncRunner(b, root, remoteB, { time })
                        var planId = ""; var chosenIds = emptySet<String>()
                        SyncJournalStore(pathA, keyA).use { a ->
                            VaultDocument(listOf(token(1))).use(a::initialize); a.bind(scope)
                            val runnerA = SyncRunner(a, root, remoteA, { time })
                            assertEquals(SyncRunResult.UP_TO_DATE, runnerA.run())
                            assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                            a.updateLocal { old -> token(1, "local-review-alias").use { old.copyOwned(entries = listOf(it)) } }
                            b.updateLocal { old -> token(1, "remote-review-alias").use { old.copyOwned(entries = listOf(it)) } }
                            assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                            assertEquals(SyncRunResult.NEEDS_RESOLUTION, runnerA.run())
                            val lease = a.acquire()
                            a.readReview(lease)!!.use { r ->
                                planId = r.id
                                a.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to MergeChoice.BOTH })
                            }
                            a.readReview(lease)!!.use { r ->
                                r.copyCandidates().use { chosenIds = it.entries.map { token -> token.id }.toSet() }
                                if (r.collisions.isNotEmpty()) a.saveReview(lease, r.id, r.revision, r.choices, r.collisions.associateWith { CollisionChoice() })
                            }
                            assertEquals(SyncRunResult.NEEDS_RESOLUTION, runnerA.run())
                            assertEquals(2L, remoteA.head().version.revision)
                        }
                        SyncJournalStore(pathA, keyA).use { a ->
                            val lease = a.acquire()
                            a.readReview(lease)!!.use { r ->
                                assertEquals(planId, r.id); assertTrue(r.ready); assertFalse(r.approved)
                                r.copyCandidates().use { assertEquals(chosenIds, it.entries.map { token -> token.id }.toSet()) }
                                a.approveReview(lease, r.id, r.revision)
                            }
                            assertEquals(SyncRunResult.UP_TO_DATE, SyncRunner(a, root, remoteA, { time }).run())
                            assertEquals(3L, remoteA.head().version.revision)
                            assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                            b.readLocal().use { local ->
                                assertEquals(chosenIds, local.entries.map { it.id }.toSet())
                                assertEquals(setOf("local-review-alias", "remote-review-alias"), local.entries.map { it.accountAlias }.toSet())
                            }
                            assertNull(a.status().reviewId); assertNull(a.status().pendingOperation)
                        }
                    }
                    keyA.fill(0)
                }
            }
        } }
    }

    @Test fun `production runners automatically recover unknown result converge two files after CAS and stop at cloud reset`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { server ->
            val port = server.start()
            register(ApiClient(port), fixture.inbox, "runner@example.test").use { user ->
                val root = user.enrollment.vaultKey
                val scope = root.scope
                val access = user.session.accessToken
                val peerAccess = fixture.emailLogin(user.email).accessToken
                val endpoint = AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")
                AccountClient(endpoint).use { client -> AccountClient(endpoint).use { peer ->
                    val realA = AccountSyncRemote(client, scope, { access })
                    val realB = AccountSyncRemote(peer, scope, { peerAccess })
                    val firstPath = directory.resolve("runner-a")
                    val keyA = ByteArray(32) { 3 }; val keyB = ByteArray(32) { 8 }
                    var lost: SyncWrite? = null
                    val lostResponse = object : SyncRemote by realA {
                        override fun write(request: SyncWrite): SyncReceipt {
                            lost = request
                            realA.write(request) // Real HTTP/SQLite commit, injected loss before journal ACK.
                            throw IOException("Injected acknowledgement loss")
                        }
                    }
                    SyncJournalStore(firstPath, keyA).use { a ->
                        VaultDocument(listOf(token(1))).use(a::initialize); a.bind(scope)
                        assertFailsWith<IOException> { SyncRunner(a, root, lostResponse, { time }).run() }
                        assertEquals(lost, a.pending(a.acquire()))
                    }
                    SyncJournalStore(firstPath, keyA).use { a ->
                        a.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
                        val replayed = mutableListOf<SyncWrite>()
                        val recovery = object : SyncRemote by realA {
                            override fun write(request: SyncWrite): SyncReceipt { replayed += request; return realA.write(request) }
                        }
                        val runnerA = SyncRunner(a, root, recovery, { time })
                        assertEquals(SyncRunResult.PROGRESS, runnerA.run())
                        assertEquals(lost, replayed.single())
                        assertEquals(1L, realA.head().version.revision)
                        assertEquals(SyncRunResult.UP_TO_DATE, runnerA.run())

                        // Second independent encrypted file and root recovered from the recovery key.
                        user.enrollment.recoveryKey.unlock(user.enrollment.bundle).use { peerRoot ->
                            SyncJournalStore(directory.resolve("runner-b"), keyB).use { b ->
                                VaultDocument().use(b::initialize); b.bind(scope)
                                val runnerB = SyncRunner(b, peerRoot, realB, { time })
                                assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                                b.readLocal().use { assertEquals(setOf(id(1), id(2)), it.entries.map { t -> t.id }.toSet()) }
                                a.updateLocal { old -> token(3).use { old.copyOwned(entries = old.entries + it) } }
                                b.updateLocal { old -> token(4).use { old.copyOwned(entries = old.entries + it) } }
                                var race = true
                                val racingA = object : SyncRemote by realA {
                                    override fun write(request: SyncWrite): SyncReceipt {
                                        if (race) { race = false; assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run()) }
                                        return realA.write(request)
                                    }
                                }
                                val contender = SyncRunner(a, root, racingA, { time })
                                assertEquals(SyncRunResult.RETRY, contender.run())
                                val oldOperation = a.status().pendingOperation
                                assertNotNull(oldOperation)
                                assertEquals(SyncRunResult.UP_TO_DATE, contender.run())
                                assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                                a.readLocal().use { left -> b.readLocal().use { right ->
                                    assertEquals((1..4).map(::id).toSet(), left.entries.map { it.id }.toSet())
                                    assertEquals(left.entries.map { it.id }, right.entries.map { it.id })
                                    left.entries.zip(right.entries).forEach { (l, r) -> l.secret.useBytes { lb -> r.secret.useBytes { rb -> assertContentEquals(lb, rb) } } }
                                } }
                                // A pending undo is held; the finalized deletion propagates automatically.
                                a.updateLocal { DeletionHistory.delete(it, id(1), time) }
                                assertEquals(SyncRunResult.WAITING_UNDO, runnerA.run())
                                val expired = VaultTime(11000, 11000, "boot")
                                assertEquals(SyncRunResult.UP_TO_DATE, SyncRunner(a, root, realA, { expired }).run())
                                assertEquals(SyncRunResult.UP_TO_DATE, runnerB.run())
                                b.readLocal().use { assertEquals(3, it.entries.size); assertEquals(id(1), it.deletions.single().tokenId) }
                                val beforeClear = realA.head()
                                val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                                client.clearSync(access, SyncClear(beforeClear.version, UUID.randomUUID().toString(), proof), scope).use { it.execute() }
                                assertEquals(SyncRunResult.RESET_REQUIRED, runnerA.run())
                                assertEquals(SyncRunResult.RESET_REQUIRED, runnerB.run())
                                assertEquals(0L, realA.head().version.revision)
                                a.readLocal().use { assertEquals(3, it.entries.size) }
                                b.readLocal().use { assertEquals(3, it.entries.size) }
                            }
                        }
                    }
                    keyA.fill(0); keyB.fill(0)
                } }
            }
        } }
    }
}
