package com.xallor.profile.storage

import com.xallor.model.*
import com.xallor.profile.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileCoordinatorTest {
    @TempDir lateinit var root: Path
    private val key=ByteArray(32) { 8 }
    private val id=UUID(0,1).toString()
    private val allowed=ProfileSession("account-A:vault-A",true,true)
    private class Adapter : ProfileAdapter {
        override val provider="github"
        override val host="api.github.com"
        var resolveCount=0;var refreshCount=0
        var answer: suspend () -> ProfileResult = { ProfileResult.Found("123","new-handle") }
        override fun accepts(target: ProfileTarget,scan: ScanContext)=scan.labelIssuer=="GitHub"
        override suspend fun resolve(target: ProfileTarget): ProfileResult { resolveCount++;return answer() }
        override suspend fun refresh(binding: ProfileBinding): ProfileResult { refreshCount++;return answer() }
    }
    private fun seed()=LocalVaultRepository(root,key).also { store ->
        store.initialize();store.updateLocal { VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){2}),id=id,accountAlias="mine"))) }
    }

    @Test fun `committed hook writes real encrypted vault and unchanged checks never wake cloud`() = runTest {
        seed().use { store ->
            var snapshot=store.readLocalWithRevision();var notifications=0;var clock=1_000_000L
            val adapter=Adapter()
            fun reload() {snapshot.second.close();snapshot=store.readLocalWithRevision()}
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{notifications++;reload()},{clock},StandardTestDispatcher(testScheduler))
            try {
                host.attach(key);host.policy(allowed)
                // Event while the optional store opens is delivered after opening, once only.
                host.prepareCommit()(id,"GitHub",clock)
                advanceUntilIdle()
                assertEquals(1,adapter.resolveCount);assertEquals(1,notifications)
                assertEquals("new-handle",ProfileMetadata.read(snapshot.second,snapshot.second.entries.single())!!.login)
                assertEquals("mine",snapshot.second.entries.single().accountAlias)
                host.prepareCommit()(id,"GitHub",clock);host.refresh();advanceUntilIdle()
                assertEquals(1,adapter.resolveCount)
                val revision=snapshot.first
                clock+=86_400_001
                host.refresh();advanceUntilIdle()
                assertEquals(1,adapter.refreshCount);assertEquals(1,notifications)
                reload();assertEquals(revision,snapshot.first)
                host.detach();host.attach(key);host.policy(allowed);advanceUntilIdle()
                assertEquals(1,adapter.refreshCount) // persisted local TTL survives reopening.
                adapter.answer={ProfileResult.Found("123","renamed-again")};clock+=86_400_001
                host.refresh();advanceUntilIdle()
                assertEquals(2,notifications);assertEquals("renamed-again",ProfileMetadata.read(snapshot.second,snapshot.second.entries.single())!!.login)
            } finally {host.close();snapshot.second.close()}
        }
    }

    @Test fun `network policy changes invalidate save tickets and reject noncooperative late response`() = runTest {
        seed().use { store ->
            val snapshot=store.readLocalWithRevision();val adapter=Adapter();val late=CompletableDeferred<ProfileResult>()
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{error("No metadata commit")},{1000L},StandardTestDispatcher(testScheduler))
            try {
                host.attach(key)
                val offlineTicket=host.prepareCommit()
                host.policy(allowed);advanceUntilIdle()
                offlineTicket(id,"GitHub",1000);advanceUntilIdle();assertEquals(0,adapter.resolveCount)
                val beforeToggle=host.prepareCommit()
                host.policy(allowed.copy(networkAllowed=false));host.policy(allowed)
                beforeToggle(id,"GitHub",1000);advanceUntilIdle();assertEquals(0,adapter.resolveCount)
                adapter.answer={withContext(NonCancellable){late.await()}}
                host.prepareCommit()(id,"GitHub",1000);runCurrent();assertEquals(1,adapter.resolveCount)
                host.policy(allowed.copy(identity=null));late.complete(ProfileResult.Found("123","late"));advanceUntilIdle()
                store.readLocal().use { assertTrue(it.extensions.isEmpty()) }
                host.policy(allowed);advanceUntilIdle();host.refresh();advanceUntilIdle()
                assertEquals(1,adapter.resolveCount) // Returning online does not look up old unbound labels.
            } finally {host.close();late.cancel();snapshot.second.close()}
        }
    }

    @Test fun `edit deletion and session identity reject stale work before real commit`() = runTest {
        seed().use { store ->
            var snapshot=store.readLocalWithRevision();val adapter=Adapter();val late=CompletableDeferred<ProfileResult>()
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{error("No metadata commit")},{1000L},StandardTestDispatcher(testScheduler))
            try {
                host.attach(key);host.policy(allowed);advanceUntilIdle()
                adapter.answer={late.await()}
                host.prepareCommit()(id,"GitHub",1000);runCurrent()
                host.invalidate(id);late.complete(ProfileResult.Found("123","late"));advanceUntilIdle()
                assertTrue(snapshot.second.extensions.isEmpty())
                val ticket=host.prepareCommit();host.policy(allowed.copy(identity="other"));ticket(id,"GitHub",1000)
                advanceUntilIdle();assertEquals(1,adapter.resolveCount)
                store.updateLocal {it.copyOwned(entries=emptyList())};snapshot.second.close();snapshot=store.readLocalWithRevision()
                host.prepareCommit()(id,"GitHub",1000);advanceUntilIdle();assertEquals(1,adapter.resolveCount)
            } finally {host.close();snapshot.second.close()}
        }
    }

    @Test fun `queued candidate cancellation empty adapters missing snapshots and corruption are isolated`() = runTest {
        seed().use { store ->
            val snapshot=store.readLocalWithRevision();val dispatcher=StandardTestDispatcher(testScheduler);val adapter=Adapter()
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{error("Unexpected commit")},{1000L},dispatcher)
            try {
                host.attach(key);host.policy(allowed);host.prepareCommit()(id,"GitHub",1000)
                host.invalidate(id);host.policy(allowed);advanceUntilIdle();assertEquals(0,adapter.resolveCount)
                host.policy(allowed.copy(unlocked=false));host.refresh();advanceUntilIdle()
                host.close();host.policy(allowed);host.refresh();host.prepareCommit()(id,"GitHub",1000)
                assertFailsWith<IllegalStateException>{host.attach(key)}
            } finally {host.close()}
            ProfileCoordinator(this,root,emptyList(),{snapshot},{error("No adapter")},{1000L},dispatcher).use {
                it.attach(key);it.policy(allowed);it.prepareCommit()(id,"GitHub",1000);it.refresh();advanceUntilIdle()
            }
            ProfileCoordinator(this,root,listOf(adapter),{null},{error("No snapshot")},{1000L},dispatcher).use {
                it.attach(key);it.policy(allowed);advanceUntilIdle();it.prepareCommit()(id,"GitHub",1000);it.refresh();advanceUntilIdle()
            }
            Files.write(root.resolve("profile-freshness.bin"),byteArrayOf(1))
            ProfileCoordinator(this,root,listOf(adapter),{snapshot},{error("Corrupt optional store")},{1000L},dispatcher).use {
                it.attach(key);it.policy(allowed);it.prepareCommit()(id,"GitHub",1000);advanceUntilIdle();it.refresh()
            }
            assertEquals(0,adapter.resolveCount);store.readLocal().use {assertEquals(1,it.entries.size)}
            snapshot.second.close()
        }
    }
    @Test fun `unrelated vault commits while lookup is pending do not discard profile`() = runTest {
        seed().use { store ->
            var snapshot=store.readLocalWithRevision();val adapter=Adapter();val reply=CompletableDeferred<ProfileResult>()
            var notifications=0
            fun reload() {snapshot.second.close();snapshot=store.readLocalWithRevision()}
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{notifications++;reload()},{1000L},StandardTestDispatcher(testScheduler))
            try {
                host.attach(key);host.policy(allowed);advanceUntilIdle()
                adapter.answer={reply.await()}
                host.prepareCommit()(id,"GitHub",1000);runCurrent();assertEquals(1,adapter.resolveCount)
                val originalRevision=snapshot.first
                // Sync stage/download can rewrite the local document even if this token is unchanged.
                store.updateLocal {it.copyOwned()}
                TokenEntry("Example","unrelated",SecretBytes(ByteArray(20){9})).use { other ->
                    store.updateLocal { it.copyOwned(entries=it.entries+other) }
                }
                reload();assertTrue(snapshot.first>originalRevision)
                reply.complete(ProfileResult.Found("123","renamed"));advanceUntilIdle()
                assertEquals(1,notifications)
                val entry=snapshot.second.entries.first {it.id==id}
                assertEquals("renamed",ProfileMetadata.read(snapshot.second,entry)?.login)
                assertEquals("mine",entry.accountAlias);assertEquals(2,snapshot.second.entries.size)
            } finally {host.close();reply.cancel();snapshot.second.close()}
        }
    }
    @Test fun `concurrent new token lookups both commit without invalidating each other`() = runTest {
        seed().use { store ->
            val secondId=UUID(0,2).toString()
            TokenEntry("GitHub","other",SecretBytes(ByteArray(20){3}),id=secondId).use {other -> store.updateLocal {it.copyOwned(entries=it.entries+other)}}
            var snapshot=store.readLocalWithRevision();val adapter=Adapter();val reply=CompletableDeferred<ProfileResult>()
            var notifications=0
            fun reload() {snapshot.second.close();snapshot=store.readLocalWithRevision()}
            val host=ProfileCoordinator(this,root,listOf(adapter),{snapshot},{notifications++;reload()},{1000L},StandardTestDispatcher(testScheduler))
            try {
                host.attach(key);host.policy(allowed);advanceUntilIdle();adapter.answer={reply.await()}
                val ticket=host.prepareCommit();ticket(id,"GitHub",1000);ticket(secondId,"GitHub",1000)
                runCurrent();assertEquals(2,adapter.resolveCount)
                reply.complete(ProfileResult.Found("123","result"));advanceUntilIdle()
                assertEquals(2,notifications)
                snapshot.second.entries.forEach {assertEquals("result",ProfileMetadata.read(snapshot.second,it)?.login)}
            } finally {host.close();snapshot.second.close();reply.cancel()}
        }
    }
}
