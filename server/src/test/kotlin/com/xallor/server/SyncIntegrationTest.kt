package com.xallor.server

import com.xallor.client.*
import com.xallor.protocol.*
import kotlinx.serialization.decodeFromString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class SyncIntegrationTest {
    @TempDir lateinit var directory: Path
    private fun proof(user: TestAccount)=user.enrollment.vaultKey.managementProof().use { it.useBytes(WireBytes::encode) }
    private fun write(user: TestAccount,head: SyncHead,text: String)=SyncWrite(head.version,UUID.randomUUID().toString(),
        SyncPayload.encode(user.enrollment.vaultKey.sealSnapshot(text.toByteArray(),head.version.epoch,head.version.revision+1)))
    private fun rejected(code: String,action: ()->Unit) {
        assertEquals(code,assertFailsWith<AccountClientException>(block=action).code)
    }
    @Test fun `slow snapshot uploads have bounded admission while health and metadata remain available`() {
        ServiceFixture(directory).use { f -> f.register().use { user -> XallorServer(f.service).use { server ->
            val port=server.start(); val sockets=mutableListOf<java.net.Socket>(); val api=ApiClient(port)
            try {
                repeat(2) {
                    val socket=java.net.Socket("127.0.0.1",port); sockets+=socket
                    socket.getOutputStream().apply {
                        write(("PUT /v1/sync/snapshot HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"+
                            "Authorization: Bearer ${user.session.accessToken}\r\nContent-Length: 1024\r\n\r\n{").toByteArray()); flush()
                    }
                }
                val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                var busy=false
                while(System.nanoTime()<deadline && !busy) {
                    val reply=api.raw("GET","/v1/sync/snapshot",token=user.session.accessToken)
                    if(reply.statusCode()==503) { assertEquals("busy",AuthJson.json.decodeFromString<ApiFailure>(reply.body()).error); busy=true }
                    else { assertEquals(200,reply.statusCode()); Thread.sleep(30) }
                }
                assertTrue(busy,"Two incomplete real HTTP bodies must hold the two payload slots")
                api.raw("GET","/health").ok(); api.raw("GET","/v1/sync/head",token=user.session.accessToken).ok()
            } finally { sockets.forEach { it.close() } }
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            var released=false
            while(System.nanoTime()<deadline && !released) {
                released=api.raw("GET","/v1/sync/snapshot",token=user.session.accessToken).statusCode()==200
                if(!released) Thread.sleep(30)
            }
            assertTrue(released,"Disconnecting incomplete uploads must release their slots")
        } } }
    }
    @Test fun `real HTTP two clients CAS races idempotent receipts and restart preserve only encrypted snapshots`() {
        ServiceFixture(directory).use { f ->
            var server=XallorServer(f.service)
            try {
                val port=server.start()
                register(ApiClient(port),f.inbox,"sync-a@example.test").use { user -> register(ApiClient(port),f.inbox,"sync-b@example.test").use { other ->
                    val scope=user.session.account.scope; val token=user.session.accessToken
                    val second=f.emailLogin(user.email)
                    AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { first ->
                        AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { peer ->
                            val empty=first.syncHead(token,scope).execute()
                            assertFalse(empty.enabled); assertNull(first.syncSnapshot(token,scope).execute().ciphertext)
                            rejected("sync_not_authorized") { first.writeSnapshot(token,write(user,empty,"no grant"),scope).execute() }
                            val authorization=SyncAuthorize(empty.version.generation,1,proof(user))
                            val initial=first.authorizeSync(token,authorization,scope).execute()
                            peer.authorizeSync(second.accessToken,authorization,scope).execute()
                            val requests=listOf(write(user,initial,"left"),write(user,initial,"right"))
                            val index=AtomicInteger()
                            val competed=race { val n=index.getAndIncrement(); (if(n==0) first else peer).writeSnapshot(if(n==0) token else second.accessToken,requests[n],scope).execute() }
                            assertEquals(1,competed.count { it.isSuccess })
                            assertEquals("revision_conflict",(competed.single { it.isFailure }.exceptionOrNull() as AccountClientException).code)
                            val receipt=competed.single { it.isSuccess }.getOrThrow()
                            // Completion-list order need not match the index assigned inside racing workers.
                            val winner=requests.indexOfFirst { it.operationId==receipt.operationId }
                            assertTrue(winner>=0)
                            assertEquals(receipt,peer.writeSnapshot(second.accessToken,requests[winner],scope).execute())
                            rejected("idempotency_conflict") { first.writeSnapshot(token,requests[winner].copy(ciphertext=requests[1-winner].ciphertext),scope).execute() }
                            val snapshot=peer.syncSnapshot(second.accessToken,scope).execute()
                            assertContentEquals((if(winner==0) "left" else "right").toByteArray(),user.enrollment.vaultKey.openSnapshot(SyncPayload.decode(snapshot.ciphertext!!),1,1))
                            val isolated=first.syncSnapshot(other.session.accessToken,other.session.account.scope).execute()
                            assertNull(isolated.ciphertext)
                            rejected("sync_epoch_conflict") { first.writeSnapshot(other.session.accessToken,requests[winner],other.session.account.scope).execute() }
                            val large="public payload ".repeat(3000)
                            val next=write(user,snapshot.head,large)
                            val duplicates=race(3) { first.writeSnapshot(token,next,scope).execute() }
                            assertTrue(duplicates.any { it.isSuccess })
                            val receipts=duplicates.map { result -> result.getOrElse { failure ->
                                assertIs<AccountClientException>(failure)
                                assertEquals(503,failure.status); assertEquals("busy",failure.code)
                                // Explicit bounded retry of the SAME operation after capacity rejection.
                                first.writeSnapshot(token,next,scope).execute()
                            } }
                            assertEquals(1,receipts.distinct().size)
                            assertEquals(2L,first.syncHead(token,scope).execute().version.revision)
                            assertEquals(receipt,first.writeSnapshot(token,requests[winner],scope).execute())
                            server.close(); f.store.close()
                            AccountStore(f.database,f.secrets).use { reopened ->
                                server=XallorServer(AccountService(reopened,f.secrets,f.inbox.sender,f.clock::get))
                                AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.start()}")).use { restarted ->
                                    val persisted=restarted.syncSnapshot(token,scope).execute()
                                    assertContentEquals(large.toByteArray(),user.enrollment.vaultKey.openSnapshot(SyncPayload.decode(persisted.ciphertext!!),1,2))
                                    assertEquals(receipts.first(),restarted.writeSnapshot(token,next,scope).execute())
                                    restarted.logout(second.accessToken).execute()
                                    rejected("invalid_credentials") { restarted.syncHead(second.accessToken,scope).execute() }
                                }
                                server.close()
                            }
                            val raw=java.nio.file.Files.readAllBytes(f.database).toString(Charsets.ISO_8859_1)
                            assertFalse(raw.contains(large)); assertFalse(raw.contains(proof(user)))
                        }
                    }
                } }
            } finally { server.close() }
        }
    }

    @Test fun `clear revokes old families and restored database requires new generation confirmation without losing decryptability`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            val sync=SyncStore(f.store); val token=user.session.accessToken; val now=f.clock.get()
            var head=sync.head(token,now)
            val bad=WireBytes.encode(ByteArray(32))
            status(401) { sync.authorize(token,SyncAuthorize(head.version.generation,1,bad),now) }
            head=sync.authorize(token,SyncAuthorize(head.version.generation,1,proof(user)),now)
            val pending=write(user,head,"before clear")
            head=sync.write(token,pending,now).head
            status(409) { sync.clear(token,SyncClear(pending.expected,UUID.randomUUID().toString(),proof(user)),now) }
            val request=SyncClear(head.version,UUID.randomUUID().toString(),proof(user))
            status(401) { sync.clear(token,request.copy(managementProof=bad),now) }
            val cleared=sync.clear(token,request,now)
            assertEquals(cleared,sync.clear(token,request,now)); assertEquals(2L,cleared.head.version.epoch)
            assertEquals(0L,sync.head(token,now).version.revision); assertTrue(cleared.head.requiresConfirmation)
            assertEquals("sync_reauthentication_required",status(403) { sync.snapshot(token,now) }.code)
            assertEquals("sync_epoch_conflict",status(409) { sync.write(token,pending,now) }.code)
            val authorization=SyncAuthorize(cleared.head.version.generation,2,proof(user),recreate=true)
            assertEquals("sync_reauthentication_required",status(403) { sync.authorize(token,authorization,now) }.code)
            val fresh=f.emailLogin(user.email)
            assertEquals("sync_confirmation_required",status(409) { sync.authorize(fresh.accessToken,authorization.copy(recreate=false),now) }.code)
            head=sync.authorize(fresh.accessToken,authorization,now)
            assertEquals("sync_reauthentication_required",status(403) { sync.write(token,write(user,head,"stale family"),now) }.code)
            head=sync.write(fresh.accessToken,write(user,head,"after explicit recreation"),now).head
            status(403) { sync.clear(fresh.accessToken,SyncClear(head.version,UUID.randomUUID().toString(),proof(user)),now+AccountStore.GRANT_TTL) }
            val restoredPath=directory.resolve("restored.db")
            ServerMaintenance.snapshot(f.database,restoredPath,f.secrets,restore=true)
            AccountStore(restoredPath,f.secrets).use { restored ->
                val service=AccountService(restored,f.secrets,f.inbox.sender,f.clock::get)
                val challenge=service.startEmail(EmailStart(user.email,EmailPurpose.LOGIN),"restored")
                val session=service.verifyEmail(EmailVerify(challenge.challengeId,f.inbox.receive().code)).session!!
                val recovered=SyncStore(restored)
                val snapshot=recovered.snapshot(session.accessToken,now)
                assertNotEquals(head.version.generation,snapshot.head.version.generation)
                assertEquals(head.version.epoch,snapshot.head.version.epoch); assertTrue(snapshot.head.requiresConfirmation)
                assertContentEquals("after explicit recreation".toByteArray(),user.enrollment.recoveryKey.unlock(user.enrollment.bundle).use {
                    it.openSnapshot(SyncPayload.decode(snapshot.ciphertext!!),2,1)
                })
                status(409) { recovered.write(session.accessToken,write(user,head,"old request"),now) }
                val confirm=SyncAuthorize(snapshot.head.version.generation,2,proof(user))
                status(409) { recovered.authorize(session.accessToken,confirm,now) }
                val accepted=recovered.authorize(session.accessToken,confirm.copy(recreate=true),now)
                assertEquals(2L,recovered.write(session.accessToken,write(user,accepted,"new restore generation"),now).head.version.revision)
            }
        } }
    }

    @Test fun `real SQL failure rolls back ciphertext generation receipts and permissions and old receipt eviction cannot replay`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            val sync=SyncStore(f.store); val token=user.session.accessToken; val now=f.clock.get()
            var head=sync.head(token,now)
            head=sync.authorize(token,SyncAuthorize(head.version.generation,1,proof(user)),now)
            fun sql(text: String)=DriverManager.getConnection("jdbc:sqlite:${f.database}").use { it.createStatement().use { s -> s.execute(text) } }
            sql("CREATE TRIGGER fail_receipt BEFORE INSERT ON sync_receipts BEGIN SELECT RAISE(ABORT,'test fault'); END")
            val first=write(user,head,"first")
            assertFails { sync.write(token,first,now) }; assertEquals(head,sync.head(token,now)); assertNull(sync.snapshot(token,now).ciphertext)
            assertFails { sync.clear(token,SyncClear(head.version,UUID.randomUUID().toString(),proof(user)),now) }
            assertEquals(head,sync.head(token,now))
            sql("DROP TRIGGER fail_receipt")
            head=sync.write(token,first,now).head
            repeat(256) { head=sync.write(token,write(user,head,"sequence $it"),now).head }
            assertEquals("revision_conflict",status(409) { sync.write(token,first,now) }.code)
            DriverManager.getConnection("jdbc:sqlite:${f.database}").use { db -> assertEquals(256,db.one("SELECT count(*) FROM sync_receipts") { it.getInt(1) }) }
            assertEquals(257L,sync.head(token,now).version.revision)
        } }
    }

    @Test fun `v1 database migration retains account sessions and refuses invalid sync HTTP bodies`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            f.store.close()
            DriverManager.getConnection("jdbc:sqlite:${f.database}").use { db ->
                for(table in listOf("sync_receipts","sync_authorizations","sync_families","sync_vaults")) db.update("DROP TABLE $table")
                db.update("PRAGMA user_version=1")
            }
            AccountStore(f.database,f.secrets).use { migrated ->
                assertEquals(user.session.account,migrated.account(user.session.accessToken,f.clock.get()))
                val service=AccountService(migrated,f.secrets,f.inbox.sender,f.clock::get)
                XallorServer(service).use { server ->
                    val api=ApiClient(server.start()); val token=user.session.accessToken
                    val head=AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=token).ok())
                    assertEquals(0L,head.version.revision)
                    assertEquals(400,api.raw("PUT","/v1/sync/snapshot","{}".toByteArray(),token).statusCode())
                    assertEquals(401,api.raw("PUT","/v1/sync/snapshot","{}".toByteArray()).statusCode())
                    assertEquals(413,api.raw("PUT","/v1/sync/snapshot",ByteArray(SyncPayload.MAX_JSON+1),token).statusCode())
                    assertEquals(413,api.raw("POST","/v1/sync/authorize",ByteArray(XallorServer.MAX_BODY+1),token).statusCode())
                    assertEquals(200,api.json("POST","/v1/sync/authorize",SyncAuthorize(head.version.generation,1,proof(user)),token).statusCode())
                    val committed=AuthJson.json.decodeFromString<SyncReceipt>(api.json("PUT","/v1/sync/snapshot",write(user,head,"migrated"),token).ok())
                    val clear=SyncClear(committed.head.version,UUID.randomUUID().toString(),proof(user))
                    assertEquals(200,api.json("POST","/v1/sync/clear",clear,token).statusCode())
                }
            }
        } }
    }
}
