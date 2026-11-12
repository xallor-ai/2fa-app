package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.io.IOException
import kotlin.test.*

/** Controlled boundaries; the server integration separately exercises actual authorization. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ResetRecoveryTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int)=UUID(0,n.toLong()).toString()
    private val identity=AccountScope(id(1),id(2))
    private val enrollment by lazy { AccountKeys.enroll(identity,"public reset fixture password".toCharArray()) }
    @AfterAll fun close()=enrollment.close()
    private val key=ByteArray(32){9}
    private class Remote(var current: SyncHead): SyncRemote {
        var authorizations=0
        var loseAck=false
        var incorrectReply=false
        var authorized: ()->Unit={}
        override fun head()=current
        override fun authorize(request: SyncAuthorize): SyncHead {
            check(request.recreate)
            authorizations++
            current=current.copy(enabled=true,requiresConfirmation=false)
            authorized()
            if(loseAck) throw IOException("Lost acknowledgement")
            return if(incorrectReply) current.copy(version=current.version.copy(revision=current.version.revision+1)) else current
        }
        override fun snapshot(): SyncSnapshot=error("No download before confirmation")
        override fun write(request: SyncWrite): SyncReceipt=error("No upload before confirmation")
    }
    private fun remote()=Remote(SyncHead(identity,SyncVersion(id(3),2,0),false,true))
    private fun store(name:String,enabled:Boolean=true)=SyncJournalStore(directory.resolve(name),key).apply {
        VaultDocument(listOf(TokenEntry("GitHub","local",SecretBytes(ByteArray(20){7}),id=id(4)))).use(::initialize)
        bind(identity,enabled)
    }
    private fun local(s:SyncJournalStore)=s.readLocal().use(VaultCodec::encode)
    @Test fun `preview is a durable gate and explicit confirmation preserves local and disabled preference`() {
        val remote=remote()
        store("durable",false).use { s ->
            val original=local(s)
            val flow=ResetRecovery(s,enrollment.vaultKey,remote)
            val shown=flow.preview()
            assertEquals(shown.version,s.status().resetTarget)
            assertEquals(0,remote.authorizations)
            assertFailsWith<StaleSyncWorkException> { s.acquire() }
            assertContentEquals(original,local(s))
        }
        SyncJournalStore(directory.resolve("durable"),key).use { s ->
            val original=local(s)
            val flow=ResetRecovery(s,enrollment.vaultKey,remote)
            flow.confirm(remote.current)
            assertNull(s.status().resetTarget);assertFalse(s.status().enabled)
            assertEquals(1,remote.authorizations);assertContentEquals(original,local(s))
        }
    }
    @Test fun `server authorization without local ack remains gated until fresh preview and confirmation`() {
        val remote=remote();remote.loseAck=true
        store("lost").use { s ->
            val original=local(s);val flow=ResetRecovery(s,enrollment.vaultKey,remote);val shown=flow.preview()
            assertFailsWith<IOException> { flow.confirm(shown) }
            assertEquals(shown.version,s.status().resetTarget)
            assertContentEquals(original,local(s))
        }
        SyncJournalStore(directory.resolve("lost"),key).use { s ->
            assertNotNull(s.status().resetTarget)
            assertEquals(SyncRunResult.RESET_REQUIRED,SyncRunner(s,enrollment.vaultKey,remote,{VaultTime(1000,1000,"boot")}).run())
            val flow=ResetRecovery(s,enrollment.vaultKey,remote);remote.loseAck=false
            flow.confirm(flow.preview());assertNull(s.status().resetTarget)
        }
    }
    @Test fun `stale preview and mismatched reply never clear the gate`() {
        val remote=remote()
        store("stale").use { s ->
            val flow=ResetRecovery(s,enrollment.vaultKey,remote);val shown=flow.preview()
            remote.current=remote.current.copy(version=remote.current.version.copy(generation=id(5),epoch=3))
            assertFailsWith<StaleResetPreviewException> { flow.confirm(shown) };assertEquals(0,remote.authorizations)
            val fresh=flow.preview()
            assertFailsWith<StaleResetPreviewException> { flow.confirm(shown) }
            remote.incorrectReply=true
            assertFailsWith<StaleResetPreviewException> { flow.confirm(fresh) }
            assertEquals(fresh.version,s.status().resetTarget)
        }
    }
    @Test fun `cancellation after server authorization and foreign account preview preserve local state`() {
        val remote=remote();var cancelled=false
        store("cancel").use { s ->
            val original=local(s)
            val flow=ResetRecovery(s,enrollment.vaultKey,remote) { check(!cancelled) }
            val shown=flow.preview();remote.authorized={cancelled=true}
            assertFailsWith<IllegalStateException> { flow.confirm(shown) }
            assertNotNull(s.status().resetTarget);assertContentEquals(original,local(s))
            cancelled=false
            remote.current=remote.current.copy(scope=AccountScope(id(8),id(9)))
            assertFailsWith<IllegalArgumentException> { flow.preview() }
            assertFailsWith<IllegalArgumentException> { flow.confirm(remote.current) }
            assertFailsWith<IllegalArgumentException> { s.holdReset(remote.current) }
            assertEquals(shown.version,s.status().resetTarget)
        }
    }
}
