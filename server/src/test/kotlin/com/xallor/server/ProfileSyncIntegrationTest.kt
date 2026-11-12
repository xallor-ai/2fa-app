package com.xallor.server

import com.xallor.client.*
import com.xallor.model.*
import com.xallor.profile.*
import com.xallor.profile.storage.ProfileStorage
import com.xallor.sync.*
import com.xallor.vault.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

/** Real CIO/SQLite/SMTP/production sync clients and encrypted files. Profile responses are fixtures,
 * not a claim of a live GitHub rename or a second Android device. */
class ProfileSyncIntegrationTest {
    @TempDir lateinit var directory: Path
    private val time=VaultTime(1000,1000,"boot")
    private val id=UUID(0,1).toString()
    private fun target(store: LocalVaultRepository,profile: ProfileStorage)=store.readLocalWithRevision().let {(rev,doc)->
        doc.use {checkNotNull(profile.target(rev,it,id))}
    }
    @Test fun `profile result survives actual sync stage and download then encrypted peer converges`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { server ->
            val port=server.start()
            register(ApiClient(port),fixture.inbox,"profile-race@example.test").use {user ->
                val root=user.enrollment.vaultKey;val scope=root.scope
                val peer=fixture.emailLogin(user.email)
                AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use {client ->
                    val remoteA=AccountSyncRemote(client,scope,{user.session.accessToken})
                    val remoteB=AccountSyncRemote(client,scope,{peer.accessToken})
                    val pathA=directory.resolve("profile-a");val keyA=ByteArray(32){7}
                    LocalVaultRepository(pathA,keyA).use {a->
                        a.initialize();a.updateLocal {VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){4}),id=id,accountAlias="mine")))}
                        a.journal.bind(scope)
                        LocalVaultRepository(directory.resolve("profile-b"),ByteArray(32){8}).use {b->
                            b.initialize();b.journal.bind(scope)
                            val runnerA=SyncRunner(a.journal,root,remoteA,{time})
                            val runnerB=SyncRunner(b.journal,root,remoteB,{time})
                            ProfileStorage(pathA,keyA).use {profile ->
                                val pending=target(a,profile);val before=a.journal.status().localRevision
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerA.run())
                                assertTrue(a.journal.status().localRevision>before)
                                val binding=ProfileBinding("github","api.github.com","123","renamed",100)
                                assertTrue(profile.apply(ProfilePatch(pending,binding,ProfileChange.DISPLAY)))
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerA.run());assertEquals(SyncRunResult.UP_TO_DATE,runnerB.run())
                                b.readLocal().use {doc->
                                    val entry=doc.entries.single();assertEquals("renamed",ProfileMetadata.read(doc,entry)?.login)
                                    assertEquals("original",entry.accountLabel);assertEquals("mine",entry.accountAlias)
                                    entry.secret.useBytes {assertContentEquals(ByteArray(20){4},it)}
                                }
                                val refreshed=target(a,profile)
                                val manifest=Files.readAllBytes(pathA.resolve("vault-state/state.bin"))
                                val cloudVersion=remoteA.head().version
                                assertTrue(profile.apply(ProfilePatch(refreshed,binding.copy(fetchedAt=200),ProfileChange.CHECKED)))
                                assertContentEquals(manifest,Files.readAllBytes(pathA.resolve("vault-state/state.bin")))
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerA.run());assertEquals(cloudVersion,remoteA.head().version)

                                val pendingRefresh=target(a,profile)
                                TokenEntry("Example","another",SecretBytes(ByteArray(20){5})).use {other->b.updateLocal {it.copyOwned(entries=it.entries+other)}}
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerB.run())
                                val preDownload=a.journal.status().localRevision
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerA.run());assertTrue(a.journal.status().localRevision>preDownload)
                                assertTrue(profile.apply(ProfilePatch(pendingRefresh,binding.copy(login="renamed-again",fetchedAt=300),ProfileChange.DISPLAY)))
                                assertEquals(SyncRunResult.UP_TO_DATE,runnerA.run());assertEquals(SyncRunResult.UP_TO_DATE,runnerB.run())
                                b.readLocal().use {doc->
                                    assertEquals(2,doc.entries.size)
                                    val entry=doc.entries.first {it.id==id};assertEquals("renamed-again",ProfileMetadata.read(doc,entry)?.login)
                                    assertEquals("mine",ProfileMetadata.display(doc,entry))
                                }
                            }
                        }
                    }
                    keyA.fill(0)
                }
            }
        } }
    }
}
