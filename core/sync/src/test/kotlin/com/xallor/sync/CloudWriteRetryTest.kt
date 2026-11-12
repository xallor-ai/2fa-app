package com.xallor.sync

import com.xallor.account.AccountKeys
import com.xallor.protocol.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import kotlin.test.*
import java.util.UUID
import java.io.IOException

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CloudWriteRetryTest {
    private fun id(n: Int)=UUID(0,n.toLong()).toString()
    private val identity=AccountScope(id(1),id(2))
    private val enrollment by lazy { AccountKeys.enroll(identity,"public cloud retry test password".toCharArray()) }
    @AfterAll fun close()=enrollment.close()
    private val head=SyncHead(identity,SyncVersion(id(3),1,4),true,false)
    private val request=SyncWrite(head.version,id(4),SyncPayload.encode(ByteArray(58)))
    private inner class Remote: SyncRemote {
        var current=head
        var rejection: Exception?=SyncRejectedException(SyncRejection.AUTHORIZATION)
        var authorized: SyncHead?=null
        var afterAuthorize: ()->Unit={}
        var authorizations=0
        val writes=mutableListOf<SyncWrite>()
        override fun head()=current
        override fun snapshot(): SyncSnapshot=error("Retry must not download/rebase")
        override fun authorize(request: SyncAuthorize): SyncHead {
            assertFalse(request.recreate);authorizations++;afterAuthorize()
            return authorized ?: current
        }
        override fun write(request: SyncWrite): SyncReceipt {
            writes+=request
            if(writes.size==1) rejection?.let { throw it }
            return SyncReceipt(current.copy(version=current.version.copy(revision=current.version.revision+1)),request.operationId)
        }
    }
    @Test fun `fresh session authorizes once and replays identical request whereas success needs no authorization`() {
        val remote=Remote()
        assertEquals(request.operationId,CloudWriteRetry(enrollment.vaultKey,remote).send(request).operationId)
        assertEquals(listOf(request,request),remote.writes);assertEquals(1,remote.authorizations)
        val ready=Remote().apply { rejection=null }
        CloudWriteRetry(enrollment.vaultKey,ready).send(request)
        assertEquals(listOf(request),ready.writes);assertEquals(0,ready.authorizations)
    }
    @Test fun `network revision and reset outcomes are not automatically rebased or recreated`() {
        for(error in listOf(IOException(),SyncRejectedException(SyncRejection.REVISION),SyncRejectedException(SyncRejection.RESET))) {
            val remote=Remote().apply { rejection=error }
            assertSame(error,assertFails { CloudWriteRetry(enrollment.vaultKey,remote).send(request) })
            assertEquals(1,remote.writes.size);assertEquals(0,remote.authorizations)
        }
        for(changed in listOf(head.copy(enabled=false),head.copy(enabled=false,requiresConfirmation=true),
            head.copy(version=head.version.copy(generation=id(5))),head.copy(version=head.version.copy(epoch=2)),
            head.copy(version=head.version.copy(revision=5)))) {
            val remote=Remote().apply { current=changed }
            assertFailsWith<SyncRejectedException> { CloudWriteRetry(enrollment.vaultKey,remote).send(request) }
            assertEquals(1,remote.writes.size);assertEquals(0,remote.authorizations)
        }
    }
    @Test fun `foreign head changed authorization and cancellation cannot send another write`() {
        val foreign=Remote().apply { current=head.copy(scope=AccountScope(id(8),id(9))) }
        assertFailsWith<IllegalArgumentException> { CloudWriteRetry(enrollment.vaultKey,foreign).send(request) }
        assertEquals(0,foreign.authorizations)
        val changed=Remote().apply { authorized=head.copy(version=head.version.copy(revision=5)) }
        assertFailsWith<IllegalArgumentException> { CloudWriteRetry(enrollment.vaultKey,changed).send(request) }
        assertEquals(1,changed.writes.size)
        var cancelled=false
        val remote=Remote().apply { afterAuthorize={cancelled=true} }
        assertFailsWith<IllegalStateException> { CloudWriteRetry(enrollment.vaultKey,remote) { check(!cancelled) }.send(request) }
        assertEquals(1,remote.writes.size)
    }
}
