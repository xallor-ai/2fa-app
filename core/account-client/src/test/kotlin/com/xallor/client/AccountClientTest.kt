package com.xallor.client

import com.sun.net.httpserver.HttpServer
import com.xallor.protocol.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.InetAddress
import javax.net.SocketFactory
import okhttp3.OkHttpClient
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

class AccountClientTest {
    private val scope = AccountScope("11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222")
    private val token = WireBytes.encode(ByteArray(32) { 5 })
    private val bundle = AccountKeyBundle(scope,PasswordParameters(WireBytes.encode(ByteArray(32))),
        "33333333-3333-4333-8333-333333333333",WireBytes.encode(ByteArray(90)),WireBytes.encode(ByteArray(90)))
    private val info = AccountInfo(scope,"alice@example.test","Alice",1)
    @Test fun `pooled socket disposal runs off caller after immediate client close`() {
        withServer { server ->
            server.createContext("/") { exchange ->
                val bytes=AuthJson.json.encodeToString(info).toByteArray()
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use {it.write(bytes)};exchange.close()
            }
            val closed=CountDownLatch(1);val closer=AtomicReference<Thread>();val closeCount=AtomicInteger()
            val sockets=object:SocketFactory() {
                override fun createSocket():Socket=object:Socket() {
                    override fun close() {closer.compareAndSet(null,Thread.currentThread());closeCount.incrementAndGet();try {super.close()} finally {closed.countDown()}}
                }
                override fun createSocket(host:String,port:Int)=createSocket().apply {connect(InetSocketAddress(host,port))}
                override fun createSocket(host:InetAddress,port:Int)=createSocket().apply {connect(InetSocketAddress(host,port))}
                override fun createSocket(host:String,port:Int,local:InetAddress,localPort:Int)=createSocket().apply {bind(InetSocketAddress(local,localPort));connect(InetSocketAddress(host,port))}
                override fun createSocket(host:InetAddress,port:Int,local:InetAddress,localPort:Int)=createSocket().apply {bind(InetSocketAddress(local,localPort));connect(InetSocketAddress(host,port))}
            }
            client(server).use {api ->
                val field=AccountClient::class.java.getDeclaredField("http").apply {isAccessible=true}
                val http=(field.get(api) as OkHttpClient).newBuilder().socketFactory(sockets).build();field.set(api,http)
                assertEquals(info,api.account(token,scope).execute());assertEquals(1,http.connectionPool.connectionCount());assertNull(closer.get())
                val owner=Thread.currentThread();api.close();api.close()
                assertFailsWith<IllegalStateException> {api.account(token,scope)}
                assertTrue(closed.await(5,TimeUnit.SECONDS));assertNotSame(owner,closer.get())
                assertEquals(1,closeCount.get());assertTrue(http.dispatcher.executorService.isShutdown)
            }
        }
    }
    private val session = SessionReply(token,token,123,456,info)
    private val grant = RegistrationAccess(token,scope,123)

    @Test fun `endpoint accepts only a credential free HTTPS origin or explicit loopback test origin`() {
        assertEquals("AccountEndpoint([REDACTED])",AccountEndpoint.https("https://example.test:8443").toString())
        for (value in listOf("oops","http://example.test","https://alice:password@example.test","https://example.test/base",
            "https://example.test?q=secret","https://example.test/#secret")) {
            val error = assertFailsWith<IllegalArgumentException> { AccountEndpoint.https(value) }
            assertEquals("Invalid account endpoint",error.message)
        }
        for (value in listOf("http://example.test","http://localhost","http://10.0.2.2","https://127.0.0.1")) {
            assertFailsWith<IllegalArgumentException> { AccountEndpoint.loopbackForTests(value) }
        }
        AccountEndpoint.loopbackForTests("http://[::1]:8787")
    }

    @Test fun `all API operations send exact methods and bodies and carry bearer only where required`() {
        val received = mutableListOf<String>()
        withServer { server ->
            server.createContext("/") { exchange ->
                val path = exchange.requestURI.path
                val body = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
                assertEquals("no-store",exchange.requestHeaders.getFirst("Cache-Control"))
                assertNull(exchange.requestURI.query)
                assertNull(exchange.requestHeaders.getFirst("Cookie"))
                val expectedBearer = if (path.startsWith("/v1/account") || path.endsWith("logout")) "Bearer $token" else null
                assertEquals(expectedBearer,exchange.requestHeaders.getFirst("Authorization"))
                val output = when (path) {
                    "/v1/auth/email/start" -> {
                        assertEquals(EmailStart(info.email,EmailPurpose.REGISTER),AuthJson.json.decodeFromString<EmailStart>(body))
                        AuthJson.json.encodeToString(ChallengeReply(scope.accountId,123))
                    }
                    "/v1/auth/email/verify" -> AuthJson.json.encodeToString(if (AuthJson.json.decodeFromString<EmailVerify>(body).code=="111111") EmailVerified(registration=grant) else EmailVerified(session=session))
                    "/v1/auth/register" -> { assertEquals(bundle,AuthJson.json.decodeFromString<RegisterRequest>(body).bundle); AuthJson.json.encodeToString(session) }
                    "/v1/auth/parameters" -> AuthJson.json.encodeToString(LoginParameters(scope,bundle.password))
                    "/v1/auth/password", "/v1/auth/refresh" -> AuthJson.json.encodeToString(session)
                    "/v1/account" -> { assertEquals("GET",exchange.requestMethod); assertEquals("",body); AuthJson.json.encodeToString(info) }
                    "/v1/account/keys" -> AuthJson.json.encodeToString(KeyBundleReply(1,bundle))
                    "/v1/account/nickname" -> { assertEquals("PATCH",exchange.requestMethod); assertEquals("Bob",AuthJson.json.decodeFromString<NicknameRequest>(body).nickname); AuthJson.json.encodeToString(info.copy(nickname="Bob")) }
                    "/v1/account/password" -> AuthJson.json.encodeToString(session.copy(account=info.copy(keyRevision=2)))
                    "/v1/auth/logout" -> { assertEquals("POST",exchange.requestMethod); AuthJson.json.encodeToString(ApiSuccess()) }
                    else -> error("Unexpected route")
                }
                synchronized(received) { received += path }
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.responseHeaders.add("Set-Cookie","tracking=should-not-return")
                val bytes = output.toByteArray(); exchange.sendResponseHeaders(200,bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }; exchange.close()
            }
            client(server).use { api ->
                assertEquals("AccountClient([REDACTED])",api.toString())
                val operation = api.startEmail(EmailStart(info.email,EmailPurpose.REGISTER))
                assertEquals("AccountCall([REDACTED])",operation.toString())
                assertEquals(scope.accountId,operation.execute().challengeId)
                assertFailsWith<IllegalStateException> { operation.execute() }
                assertEquals(grant,api.verifyEmail(EmailVerify(scope.accountId,"111111")).execute().registration)
                assertEquals(session,api.verifyEmail(EmailVerify(scope.accountId,"222222")).execute().session)
                assertEquals(session,api.register(RegisterRequest(token,info.nickname,bundle,token,token)).execute())
                assertEquals(scope,api.parameters(ParametersRequest(info.email)).execute().scope)
                assertEquals(session,api.passwordLogin(PasswordLogin(info.email,token),scope).execute())
                assertEquals(session,api.refresh(RefreshRequest(token),scope).execute())
                assertEquals(info,api.account(token,scope).execute())
                assertEquals(bundle,api.keys(token,scope).execute().bundle)
                assertEquals("Bob",api.nickname(token,NicknameRequest("Bob"),scope).execute().nickname)
                assertEquals(2L,api.changePassword(token,PasswordChangeRequest(1,bundle,token,token)).execute().account.keyRevision)
                assertTrue(api.logout(token).execute().ok)
                api.close()
                assertFailsWith<IllegalStateException> { api.account(token,scope) }
            }
            assertEquals(12,received.size)
        }
    }

    @Test fun `untrusted replies redirects fixed or chunked oversize and malformed bodies fail closed`() {
        val replies = listOf(
            Reply(302,"{}",headers=mapOf("Location" to "/capture")),
            Reply(200,"{}",type="text/html"), Reply(200,"{}",type="application/json; charset=iso-8859-1"),
            Reply(200,"x".repeat(AccountClient.MAX_BYTES+1)), Reply(200,"x".repeat(AccountClient.MAX_BYTES+1),chunked=true),
            Reply(200,"{}"),Reply(200,"{broken"), Reply(200,"{}",bytes=byteArrayOf(0xc0.toByte(),0xaf.toByte())),
            Reply(200,AuthJson.json.encodeToString(info.copy(keyRevision=0))),
            Reply(200,AuthJson.json.encodeToString(info.copy(email="invalid"))),
            Reply(200,AuthJson.json.encodeToString(info.copy(nickname="bad\u0000"))),
            Reply(401,"{\"error\":\"private-secret-url@example.test\"}"),
            Reply(429,"{\"error\":\"rate_limited\"}"), Reply(503,"not-json"),
            Reply(200,AuthJson.json.encodeToString(info.copy(scope=scope.copy(accountId="44444444-4444-4444-8444-444444444444")))))
        withReplies(replies) { api ->
            replies.forEachIndexed { index, _ ->
                val error = assertFailsWith<AccountClientException> { api.account(token,scope).execute() }
                val rejected = index in 11..12
                assertEquals(if (rejected) AccountClientException.Kind.REJECTED else AccountClientException.Kind.PROTOCOL,error.kind)
                if (index==11) assertEquals("request_rejected",error.code)
                if (index==12) { assertEquals("rate_limited",error.code); assertEquals(429,error.status) }
                assertFalse(error.toString().contains("private-secret")); assertNull(error.cause)
            }
        }
    }

    @Test fun `a server retry hint must not replay a refresh request`() {
        withReplies(listOf(Reply(503,"{\"error\":\"unavailable\"}",headers=mapOf("Retry-After" to "0")))) { api ->
            val error = assertFailsWith<AccountClientException> { api.refresh(RefreshRequest(token),scope).execute() }
            assertEquals(AccountClientException.Kind.REJECTED,error.kind)
            assertEquals(503,error.status)
        }
    }

    @Test fun `identity mismatches invalid sessions and mutually exclusive email results are rejected`() {
        val other = scope.copy(accountId="44444444-4444-4444-8444-444444444444")
        withReplies(listOf(
            Reply(200,AuthJson.json.encodeToString(EmailVerified())),
            Reply(200,AuthJson.json.encodeToString(EmailVerified(grant,session))),
            Reply(200,AuthJson.json.encodeToString(session.copy(accessToken="bad"))),
            Reply(200,AuthJson.json.encodeToString(session.copy(expiresAt=500))),
            Reply(200,AuthJson.json.encodeToString(session.copy(account=info.copy(email="other@example.test")))),
            Reply(200,AuthJson.json.encodeToString(KeyBundleReply(1,bundle.copy(scope=other)))),
            Reply(200,AuthJson.json.encodeToString(session)),
            Reply(200,AuthJson.json.encodeToString(ApiSuccess(false)))
        )) { api ->
            val operations = listOf(api.verifyEmail(EmailVerify(scope.accountId,"123456")),api.verifyEmail(EmailVerify(scope.accountId,"123456")),
                api.refresh(RefreshRequest(token),scope),api.refresh(RefreshRequest(token),scope),api.passwordLogin(PasswordLogin(info.email,token),scope),
                api.keys(token,scope),api.changePassword(token,PasswordChangeRequest(1,bundle,token,token)),api.logout(token))
            operations.forEach { assertEquals(AccountClientException.Kind.PROTOCOL,assertFailsWith<AccountClientException> { it.execute() }.kind) }
            assertFailsWith<IllegalArgumentException> { api.account("invalid-token",scope) }
            assertFailsWith<IllegalArgumentException> { api.startEmail(EmailStart("x".repeat(AccountClient.MAX_BYTES),EmailPurpose.LOGIN)) }
        }
    }

    @Test fun `cancellation before and during I O rejects late results and closing client cancels every pending call`() {
        withServer { server ->
            val arrived = CountDownLatch(1); val release = CountDownLatch(1)
            server.createContext("/") { exchange ->
                arrived.countDown(); release.await(5,TimeUnit.SECONDS)
                runCatching { val bytes=AuthJson.json.encodeToString(info).toByteArray(); exchange.responseHeaders.add("Content-Type","application/json"); exchange.sendResponseHeaders(200,bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) } }
                exchange.close()
            }
            client(server).use { api ->
                val before = api.account(token,scope); before.close(); before.close()
                assertFailsWith<CancellationException> { before.execute() }
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val ongoing = api.account(token,scope)
                    val result = executor.submit<Throwable?> { runCatching { ongoing.execute() }.exceptionOrNull() }
                    assertTrue(arrived.await(5,TimeUnit.SECONDS))
                    val pending = api.account(token,scope)
                    api.close(); release.countDown()
                    assertIs<CancellationException>(result.get(5,TimeUnit.SECONDS))
                    assertFailsWith<CancellationException> { pending.execute() }
                } finally { release.countDown(); executor.shutdownNow() }
            }
        }
        // No responder: a real refused connection is sanitized instead of leaking URL/query.
        val closed = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val port = closed.address.port; closed.start(); closed.stop(0)
        AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { api ->
            val failure = assertFailsWith<AccountClientException> { api.account(token,scope).execute() }
            assertEquals(AccountClientException.Kind.NETWORK,failure.kind); assertNull(failure.cause)
        }
    }

    @Test fun `sync responses bind identity generation revision and operation with a separate bounded snapshot channel`() {
        val version=SyncVersion(scope.accountId,1,0)
        val empty=SyncHead(scope,version,false)
        val enabled=empty.copy(enabled=true)
        val published=enabled.copy(version=version.copy(revision=1))
        val payload=SyncPayload.encode(ByteArray(20_000))
        val snapshot=SyncSnapshot(published,payload)
        val write=SyncWrite(version,scope.vaultId,payload)
        val receipt=SyncReceipt(published,write.operationId)
        val cleared=SyncHead(scope,SyncVersion(scope.vaultId,2,0),false,true)
        val clear=SyncClear(published.version,scope.accountId,token)
        withReplies(listOf(
            Reply(200,AuthJson.json.encodeToString(empty)),
            Reply(200,AuthJson.json.encodeToString(enabled)),
            Reply(200,AuthJson.json.encodeToString(receipt)),
            Reply(200,AuthJson.json.encodeToString(snapshot)),
            Reply(200,AuthJson.json.encodeToString(SyncReceipt(cleared,clear.operationId))),
        )) { api ->
            assertEquals(empty,api.syncHead(token,scope).execute())
            assertEquals(enabled,api.authorizeSync(token,SyncAuthorize(version.generation,1,token),scope).execute())
            assertEquals(receipt,api.writeSnapshot(token,write,scope).execute())
            assertEquals(snapshot,api.syncSnapshot(token,scope).execute())
            assertEquals(cleared,api.clearSync(token,clear,scope).execute().head)
        }
        val other=scope.copy(accountId=scope.vaultId)
        val bad=listOf(
            Reply(200,AuthJson.json.encodeToString(empty.copy(scope=other))),
            Reply(200,AuthJson.json.encodeToString(snapshot.copy(head=published.copy(scope=other)))),
            Reply(200,AuthJson.json.encodeToString(enabled.copy(version=version.copy(epoch=2)))),
            Reply(200,AuthJson.json.encodeToString(receipt.copy(head=published.copy(version=version.copy(revision=2))))),
            Reply(200,AuthJson.json.encodeToString(SyncReceipt(cleared,scope.vaultId))),
            Reply(200," ".repeat(SyncPayload.MAX_JSON+1),chunked=true),
        )
        withReplies(bad) { api ->
            val calls=listOf(api.syncHead(token,scope),api.syncSnapshot(token,scope),
                api.authorizeSync(token,SyncAuthorize(version.generation,1,token),scope),
                api.writeSnapshot(token,write,scope),api.clearSync(token,clear,scope),api.syncSnapshot(token,scope))
            calls.forEach { assertEquals(AccountClientException.Kind.PROTOCOL,assertFailsWith<AccountClientException> { it.execute() }.kind) }
        }
        val codes=listOf("sync_epoch_conflict","sync_not_authorized","sync_reauthentication_required","sync_confirmation_required","idempotency_conflict")
        withReplies(codes.map { Reply(409,AuthJson.json.encodeToString(ApiFailure(it))) }) { api ->
            codes.forEach { assertEquals(it,assertFailsWith<AccountClientException> { api.syncHead(token,scope).execute() }.code) }
        }
    }

    private data class Reply(val status: Int,val text: String,val type: String="application/json",val chunked: Boolean=false,
        val bytes: ByteArray?=null,val headers: Map<String,String> = emptyMap())
    private fun withReplies(replies: List<Reply>, block: (AccountClient)->Unit) = withServer { server ->
        val index = AtomicInteger()
        server.createContext("/") { exchange ->
            val reply = replies[index.getAndIncrement()]
            exchange.requestBody.close()
            exchange.responseHeaders.add("Content-Type",reply.type)
            reply.headers.forEach { (key,value) -> exchange.responseHeaders.add(key,value) }
            val bytes = reply.bytes ?: reply.text.toByteArray()
            exchange.sendResponseHeaders(reply.status,if(reply.chunked) 0L else bytes.size.toLong())
            runCatching { exchange.responseBody.use { it.write(bytes) } }; exchange.close()
        }
        client(server).use(block)
        assertEquals(replies.size,index.get(),"No redirects or implicit retries")
    }
    private fun client(server: HttpServer) = AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.address.port}"))
    private fun withServer(block: (HttpServer)->Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val executor = Executors.newCachedThreadPool()
        server.executor=executor; server.start()
        try { block(server) } finally { server.stop(0); executor.shutdownNow() }
    }
}
