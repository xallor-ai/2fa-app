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

class CloudMutationIntegrationTest {
    @TempDir lateinit var directory: Path
    private val time=VaultTime(1000,1000,"boot")
    @Test fun `manual edits and clear survive unknown receipts while disabled local vault remains unchanged`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { server ->
            val port=server.start()
            register(ApiClient(port),fixture.inbox,"cloud-editor@example.test").use { user ->
                val root=user.enrollment.vaultKey;val scope=root.scope;var access=user.session.accessToken
                AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { client ->
                    val remote=AccountSyncRemote(client,scope,{access})
                    val localPath=directory.resolve("primary-local")
                    SyncJournalStore(localPath,ByteArray(32){1}).use { local ->
                        val id=UUID.randomUUID().toString()
                        VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){7}),id=id))).use(local::initialize)
                        local.bind(scope);val runner=SyncRunner(local,root,remote,{time})
                        assertEquals(SyncRunResult.UP_TO_DATE,runner.run());local.setEnabled(false)
                        val originalLocal=Files.readAllBytes(localPath.resolve("state.bin"))
                        val actions=directory.resolve("manual-actions");val deviceKey=ByteArray(32){8}
                        val source=client.syncSnapshot(access,scope).execute()
                        val action=CloudMutationStore(actions,deviceKey,scope).use { pending ->
                            SyncEncryption.open(source,root).use { original -> CloudEdits.edit(original,id,"GitHub Cloud","cloud-name",null,"github").use {
                                pending.stageWrite(source,it,root,time)
                            } }
                        }
                        val receipt=client.writeSnapshot(access,action.write!!,scope).execute() // Simulate lost local ACK after a real service commit.
                        CloudMutationStore(actions,deviceKey,scope).use { pending ->
                            val retried=pending.pending()!!;assertEquals(action.write,retried.write)
                            val duplicate=client.writeSnapshot(access,retried.write!!,scope).execute()
                            assertEquals(receipt,duplicate);pending.acknowledge(duplicate);assertNull(pending.pending())
                            assertEquals(2L,client.syncHead(access,scope).execute().version.revision)
                            val current=client.syncSnapshot(access,scope).execute()
                            SyncEncryption.open(current,root).use { cloud ->
                                assertEquals("cloud-name",cloud.vault.entries.single().accountAlias)
                                CloudEdits.delete(cloud,id,1000).use { deleted ->
                                    val deletion=pending.stageWrite(current,deleted,root,time)
                                    pending.acknowledge(client.writeSnapshot(access,deletion.write!!,scope).execute())
                                }
                            }
                            SyncEncryption.open(client.syncSnapshot(access,scope).execute(),root).use {
                                assertTrue(it.vault.entries.isEmpty());assertEquals(id,it.vault.deletions.single().tokenId)
                            }
                            assertContentEquals(originalLocal,Files.readAllBytes(localPath.resolve("state.bin")))
                            val count=server.syncRequestCount
                            assertEquals(SyncRunResult.DISABLED,runner.run());assertEquals(count,server.syncRequestCount)
                            // Real competing CAS makes a stale clear fail, and its encrypted draft remains pending.
                            val before=client.syncSnapshot(access,scope).execute();val clear=pending.stageClear(before.head,root)
                            SyncEncryption.open(before,root).use { current ->
                                client.writeSnapshot(access,SyncEncryption.prepare(current,root,before.head.version),scope).execute()
                            }
                            assertEquals("revision_conflict",assertFailsWith<AccountClientException> { client.clearSync(access,clear.clear!!,scope).execute() }.code)
                            assertEquals(clear.id,pending.pending()!!.id);pending.discard(clear.id)
                            val fresh=client.syncHead(access,scope).execute();pending.stageClear(fresh,root)
                        }
                        val cleared=CloudMutationStore(actions,deviceKey,scope).use { pending ->
                            client.clearSync(access,pending.pending()!!.clear!!,scope).execute()
                        }
                        CloudMutationStore(actions,deviceKey,scope).use { pending ->
                            val repeated=client.clearSync(access,pending.pending()!!.clear!!,scope).execute()
                            assertEquals(cleared,repeated);pending.acknowledge(repeated);pending.collectOrphans()
                        }
                        assertContentEquals(originalLocal,Files.readAllBytes(localPath.resolve("state.bin")))
                        local.readLocal().use { assertEquals("original",it.entries.single().accountLabel) }
                        local.setEnabled(true);assertEquals(SyncRunResult.RESET_REQUIRED,runner.run())
                        access=fixture.emailLogin(user.email).accessToken
                        val recovery=ResetRecovery(local,root,remote)
                        val shown=recovery.preview()
                        assertNotNull(local.status().resetTarget)
                        recovery.confirm(shown)
                        assertEquals(SyncRunResult.UP_TO_DATE,runner.run())
                        SyncEncryption.open(client.syncSnapshot(access,scope).execute(),root).use { assertEquals("original",it.vault.entries.single().accountLabel) }
                    }
                }
            }
        } }
    }
}
