package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.io.IOException
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CloudMutationStoreTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int)=UUID(0,n.toLong()).toString()
    private val scope=AccountScope(id(100),id(101))
    private val key=ByteArray(32){4}
    private val head=SyncHead(scope,SyncVersion(id(102),1,1),true)
    private val clock=VaultTime(1000,1000,"boot")
    private val enrolled by lazy { AccountKeys.enroll(scope,"public cloud action password".toCharArray()) }
    @AfterAll fun closeKeys()=enrolled.close()
    private fun document()=SyncDocument(VaultDocument(listOf(TokenEntry("GitHub","original-account",SecretBytes(ByteArray(20){5}),OtpParameters(OtpAlgorithm.SHA256,8,60),id(1))),
        groups=listOf(TokenGroup(id(2),"Work")),extensions=JsonObject(mapOf("unknown" to JsonPrimitive("preserved-private-extension")))))
    private fun snapshot(doc: SyncDocument): SyncSnapshot {
        val request=SyncEncryption.prepare(doc,enrolled.vaultKey,head.version.copy(revision=0))
        return SyncSnapshot(head,request.ciphertext)
    }
    private fun receipt(write: SyncWrite)=SyncReceipt(head.copy(version=write.expected.copy(revision=write.expected.revision+1)),write.operationId)

    @Test fun `unknown result reopens exact request and matching ack removes only that action`() {
        val folder=directory.resolve("reopen")
        document().use { original -> CloudEdits.edit(original,id(1),"Cloud service","cloud-alias",id(2),"github").use { edited ->
            val source=snapshot(original)
            val staged=CloudMutationStore(folder,key,scope).use { store ->
                assertNull(store.pending())
                val pending=store.stageWrite(source,edited,enrolled.vaultKey,clock)
                assertFailsWith<PendingCloudMutationException> { store.stageWrite(source,edited,enrolled.vaultKey,clock) }
                assertFailsWith<PendingCloudMutationException> { store.stageClear(head,enrolled.vaultKey) }
                pending
            }
            CloudMutationStore(folder,key,scope).use { store ->
                val pending=store.pending()!!;assertEquals(staged.id,pending.id);assertEquals(staged.write,pending.write)
                assertNull(pending.clear);assertEquals("CloudMutation([REDACTED])",pending.toString())
                val ack=receipt(pending.write!!)
                SyncEncryption.open(SyncSnapshot(ack.head,pending.write.ciphertext),enrolled.vaultKey).use {
                    val row=it.vault.entries.single();assertEquals("original-account",row.accountLabel);assertEquals("cloud-alias",row.accountAlias)
                    assertEquals(OtpParameters(OtpAlgorithm.SHA256,8,60),row.parameters);assertEquals(id(2),row.groupId);assertEquals("github",row.iconId)
                    original.vault.entries.single().secret.useBytes { a -> row.secret.useBytes { b -> assertContentEquals(a,b) } }
                    assertEquals(original.vault.extensions,it.vault.extensions)
                }
                assertFails { store.acknowledge(ack.copy(operationId=id(99))) };assertNotNull(store.pending())
                assertFails { store.acknowledge(ack.copy(head=ack.head.copy(version=head.version))) }
                store.acknowledge(ack);assertNull(store.pending());store.collectOrphans()
                assertEquals("CloudMutationStore([REDACTED])",store.toString())
            }
            assertNull(original.vault.entries.single().accountAlias)
            Files.walk(folder).use { paths -> paths.filter { Files.isRegularFile(it) }.forEach {
                val text=Files.readAllBytes(it).toString(Charsets.ISO_8859_1)
                assertFalse(text.contains("cloud-alias"));assertFalse(text.contains("original-account"));assertFalse(text.contains("preserved-private-extension"))
            } }
        } }
    }
    @Test fun `clear request is durable and requires matching generation epoch receipt or explicit discard`() {
        val folder=directory.resolve("clear")
        val request=CloudMutationStore(folder,key,scope).use { it.stageClear(head,enrolled.vaultKey) }
        CloudMutationStore(folder,key,scope).use { store ->
            assertEquals(request.clear,store.pending()!!.clear);assertNull(store.pending()!!.write)
            assertFails { store.discard(id(9)) };assertNotNull(store.pending())
            val cleared=SyncReceipt(head.copy(version=SyncVersion(id(104),2,0),enabled=false,requiresConfirmation=true),request.id)
            assertFails { store.acknowledge(cleared.copy(head=cleared.head.copy(version=SyncVersion(id(104),1,0)))) }
            store.acknowledge(cleared);assertNull(store.pending())
            val again=store.stageClear(head,enrolled.vaultKey);store.discard(again.id);assertNull(store.pending())
        }
    }
    @Test fun `failed manifest commit and close do not publish orphan staged writes`() {
        var fail=true
        val folder=directory.resolve("failure")
        document().use { original -> CloudEdits.delete(original,id(1),1000).use { deleted ->
            CloudMutationStore(folder,key,scope,beforeCommit={ if(fail) throw IOException("fixture commit failure") }).use { store ->
                assertFailsWith<IOException> { store.stageWrite(snapshot(original),deleted,enrolled.vaultKey,clock) }
                assertNull(store.pending());fail=false
                val next=store.stageWrite(snapshot(original),deleted,enrolled.vaultKey,clock)
                val ack=receipt(next.write!!)
                SyncEncryption.open(SyncSnapshot(ack.head,next.write.ciphertext),enrolled.vaultKey).use {
                    assertTrue(it.vault.entries.isEmpty());assertEquals(id(1),it.vault.deletions.single().tokenId)
                    assertEquals(original.vault.extensions,it.vault.extensions)
                }
                store.acknowledge(ack);store.collectOrphans()
                store.close();assertFails { store.stageClear(head,enrolled.vaultKey) }
            }
        } }
    }
    @Test fun `close at commit boundary refuses late action and preserves encrypted previous state`() {
        val folder=directory.resolve("late")
        lateinit var store: CloudMutationStore
        store=CloudMutationStore(folder,key,scope,beforeCommit={store.close()})
        assertFails { store.stageClear(head,enrolled.vaultKey) }
        CloudMutationStore(folder,key,scope).use { assertNull(it.pending()) }
    }
    @Test fun `account isolation wrong scope invalid edits and corrupt pointer fail closed`() {
        val folder=directory.resolve("identity")
        val other=AccountScope(id(200),id(201))
        document().use { original ->
            assertFails { CloudEdits.edit(original,id(99),"other",null,null,null) }
            assertFails { CloudEdits.edit(original,id(1),"other",null,id(98),null) }
            assertFails { CloudEdits.delete(original,id(99),1000) }
            CloudMutationStore(folder,key,other).use { store ->
                assertFails { store.stageWrite(snapshot(original),original,enrolled.vaultKey,clock) }
                assertFails { store.stageClear(head,enrolled.vaultKey) }
                assertNull(store.pending())
            }
            CloudMutationStore(folder,key,scope).use { it.stageClear(head,enrolled.vaultKey) }
        }
        val path=folder.resolve("${scope.accountId}_${scope.vaultId}/action.bin")
        val bytes=Files.readAllBytes(path);bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte();Files.write(path,bytes)
        CloudMutationStore(folder,key,scope).use { store ->
            assertFails { store.pending() };assertFails { store.stageClear(head,enrolled.vaultKey) };assertFails { store.collectOrphans() }
        }
        assertContentEquals(bytes,Files.readAllBytes(path))
    }
    @Test fun `garbage collection preserves current action and unknown files`() {
        val folder=directory.resolve("collect")
        CloudMutationStore(folder,key,scope).use { store ->
            val current=store.stageClear(head,enrolled.vaultKey)
            val account=folder.resolve("${scope.accountId}_${scope.vaultId}")
            val unknown=Files.createDirectories(account.resolve("keep-this"));Files.writeString(unknown.resolve("note.txt"),"not generated")
            val orphan=Files.createDirectories(account.resolve(id(300)));Files.writeString(orphan.resolve("orphan.bin"),"fixture")
            store.collectOrphans();assertFalse(Files.exists(orphan));assertTrue(Files.exists(unknown.resolve("note.txt")))
            assertEquals(current.id,store.pending()!!.id)
        }
    }
}
