package com.xallor.github

import com.xallor.profile.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.net.Socket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import javax.net.SocketFactory
import com.sun.net.httpserver.HttpServer
import kotlin.test.*

class GitHubProfileAdapterTest {
    private val target=ProfileTarget("entry",1,"GitHub","octocat")
    private val scan=ScanContext(ProfileSource.STANDARD_QR,"GitHub",true,0,true)
    private val binding=ProfileBinding("github","api.github.com","583231","old-name",0)
    private fun body(id:String="583231",login:String="octocat",type:String="User")="""{"id":$id,"login":"$login","type":"$type","unneeded":"ignored"}"""
    private class Transport(var reply:Reply) : PublicTransport {
        val paths=mutableListOf<String>();var failure:Exception?=null;var closed=false;var onGet:()->Unit={}
        override suspend fun get(path:String):Reply { paths+=path;onGet();failure?.let {throw it};return reply }
        override fun close() {closed=true}
    }
    @Test fun `public transport pooled socket teardown is off caller`() = runBlocking<Unit> {
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") {exchange->
            val bytes=body().toByteArray();exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use {it.write(bytes)};exchange.close()
        };server.start()
        val finished=CountDownLatch(1);val closedBy=AtomicReference<Thread>()
        val delegate=SocketFactory.getDefault()
        val sockets=object:SocketFactory() {
            override fun createSocket():Socket=object:Socket() {override fun close() {closedBy.compareAndSet(null,Thread.currentThread());try {super.close()} finally {finished.countDown()}}}
            override fun createSocket(host:String,port:Int)=delegate.createSocket(host,port)
            override fun createSocket(host:InetAddress,port:Int)=delegate.createSocket(host,port)
            override fun createSocket(host:String,port:Int,local:InetAddress,localPort:Int)=delegate.createSocket(host,port,local,localPort)
            override fun createSocket(host:InetAddress,port:Int,local:InetAddress,localPort:Int)=delegate.createSocket(host,port,local,localPort)
        }
        // A deterministic real TCP observer; the response and local URL are Unit fixtures,
        // never substituted for the explicit Android/public-GitHub acceptance test.
        val client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).socketFactory(sockets).addInterceptor {chain->
            chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.address.port}/").build())
        }.build()
        val transport=GitHubTransport(client)
        try {
            assertEquals(200,transport.get("/users/octocat").code)
            assertEquals(1,client.connectionPool.connectionCount());assertNull(closedBy.get())
            val owner=Thread.currentThread();transport.close();transport.close()
            assertTrue(withContext(Dispatchers.IO) {finished.await(5,TimeUnit.SECONDS)})
            assertNotSame(owner,closedBy.get());assertTrue(client.dispatcher.executorService.isShutdown)
        } finally {transport.close();server.stop(0)}
    }
    @Test fun `only exact GitHub issuer and supported handles qualify`() = runBlocking<Unit> {
        val t=Transport(Reply(200,body()));val a=GitHubProfileAdapter(t){1000}
        assertTrue(a.accepts(target,scan));assertFalse(a.accepts(target,scan.copy(labelIssuer=null)))
        for(name in listOf("user@example.com", "-user", "user-", "a--b", "a".repeat(40),"../user","name/other")) {
            assertFalse(a.accepts(target.copy(accountLabel=name),scan))
        }
        assertFalse(a.accepts(target.copy(issuer="GitHub Enterprise"),scan))
        assertEquals(ProfileResult.Unsupported,a.resolve(target.copy(issuer="Other")))
        assertEquals(ProfileResult.Unsupported,a.resolve(target.copy(accountLabel="invalid/name")))
        for(b in listOf(binding.copy(provider="other"),binding.copy(host="other.example"),binding.copy(remoteId="abc"),binding.copy(remoteId="0"),binding.copy(remoteId="9999999999999999999"))) assertEquals(ProfileResult.Unsupported,a.refresh(b))
        assertTrue(t.paths.isEmpty());a.close();assertTrue(t.closed)
    }
    @Test fun `resolve checks handle while refresh requests durable id only`() = runBlocking<Unit> {
        val t=Transport(Reply(200,body(login="OctoCat")));val a=GitHubProfileAdapter(t){1000}
        assertEquals(ProfileResult.Found("583231","OctoCat"),a.resolve(target))
        t.reply=Reply(200,body(login="renamed"));assertEquals(ProfileResult.Unsupported,a.resolve(target))
        assertEquals(ProfileResult.Found("583231","renamed"),a.refresh(binding))
        t.reply=Reply(200,body(id="99"));assertEquals(ProfileResult.Unsupported,a.refresh(binding))
        assertEquals(listOf("/users/octocat","/users/octocat","/user/583231","/user/583231"),t.paths)
    }
    @Test fun `invalid JSON identities organization and oversized bodies are ignored`() = runBlocking<Unit> {
        for(value in listOf("{", "[]", "{}", body(id="\"583231\""),body(id="-1"),body(id="1.0"),body(login="-bad"),body(type="Organization"),
            """{"id":583231,"login":1,"type":"User"}""", """{"id":583231,"login":"octocat","type":null}""", " ".repeat(MAX_BODY+1))) {
            val a=GitHubProfileAdapter(Transport(Reply(200,value))){1000}
            assertEquals(ProfileResult.Unsupported,a.resolve(target))
        }
    }
    @Test fun `redirect auth not-found and server failures are distinct`() = runBlocking<Unit> {
        for((code,want) in listOf(301 to ProfileResult.Unsupported,302 to ProfileResult.Unsupported,401 to ProfileResult.Unsupported,404 to ProfileResult.Missing,500 to ProfileResult.RetryAfter(5000),503 to ProfileResult.RetryAfter(5000))) {
            val a=GitHubProfileAdapter(Transport(Reply(code))){1000};assertEquals(want,a.resolve(target))
        }
        val t=Transport(Reply(200));val a=GitHubProfileAdapter(t){1000};t.failure=IOException("not exposed")
        assertEquals(ProfileResult.RetryAfter(5000),a.resolve(target));t.failure=CancellationException()
        assertFailsWith<CancellationException> {a.resolve(target)}
    }
    @Test fun `rate limits are shared across labels and ids and preserve server delay`() = runBlocking<Unit> {
        var now=1_000_000L;val t=Transport(Reply(429,retryAfter="120",reset="1300"));val a=GitHubProfileAdapter(t){now}
        assertEquals(ProfileResult.RetryAfter(300_000),a.resolve(target));t.reply=Reply(200,body())
        now+=1000;assertEquals(ProfileResult.RetryAfter(299_000),a.refresh(binding));assertEquals(1,t.paths.size)
        now=1_300_000;assertIs<ProfileResult.Found>(a.refresh(binding));assertEquals(2,t.paths.size)
        for(header in listOf("invalid","-1","Thu, 01 Jan 1970 00:00:00 GMT")) {
            assertEquals(ProfileResult.RetryAfter(60_000),GitHubProfileAdapter(Transport(Reply(403,retryAfter=header))){now}.resolve(target))
        }
        assertEquals(ProfileResult.RetryAfter(200_000),GitHubProfileAdapter(Transport(Reply(403,retryAfter="Thu, 01 Jan 1970 00:25:00 GMT"))){now}.resolve(target))
        val huge=GitHubProfileAdapter(Transport(Reply(429,retryAfter=Long.MAX_VALUE.toString()))){now}
        assertEquals(ProfileResult.RetryAfter(Long.MAX_VALUE),huge.resolve(target))
        assertEquals(ProfileResult.RetryAfter(Long.MAX_VALUE-now),huge.refresh(binding))
    }
    @Test fun `HTTP boundary fixes host path headers and limits body before JSON parsing`() = runBlocking<Unit> {
        val seen=mutableListOf<Request>();var value=body();var code=200
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            seen+=chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .header("Retry-After","60").header("X-RateLimit-Reset","1000").body(value.toResponseBody()).build()
        }.build()
        GitHubTransport(client).use { transport ->
            val reply=transport.get("/users/octocat");assertEquals(value,reply.body);assertEquals("60",reply.retryAfter);assertEquals("1000",reply.reset)
            val request=seen.single();assertEquals("https://api.github.com/users/octocat",request.url.toString());assertNull(request.header("Authorization"))
            assertEquals("2026-03-10",request.header("X-GitHub-Api-Version"));assertEquals("Xallor-Profile/0.1",request.header("User-Agent"))
            assertFailsWith<IllegalArgumentException> {transport.get("//evil.example/token")}
            value="x".repeat(MAX_BODY+1);assertEquals(0,transport.get("/user/583231").code)
            code=302;value="";assertEquals(302,transport.get("/user/583231").code);assertEquals(3,seen.size)
        }
    }
    @Test fun `retry-after starts at response receipt not the earlier request start`() = runBlocking<Unit> {
        var now=1_000_000L;val t=Transport(Reply(429,retryAfter="120"));t.onGet={now+=5000}
        val a=GitHubProfileAdapter(t){now}
        assertEquals(ProfileResult.RetryAfter(120_000),a.resolve(target))
        assertEquals(ProfileResult.RetryAfter(120_000),a.refresh(binding));assertEquals(1,t.paths.size)
        now+=119_999;assertEquals(ProfileResult.RetryAfter(1),a.refresh(binding));assertEquals(1,t.paths.size)
    }
    @Test fun `transport network failure and cancellation release their calls`() = runBlocking<Unit> {
        val failClient=OkHttpClient.Builder().addInterceptor {throw IOException("private details")}.build()
        GitHubTransport(failClient).use {assertEquals(503,it.get("/user/583231").code)}
        val started=CompletableDeferred<Unit>();val release=CountDownLatch(1)
        val client=OkHttpClient.Builder().addInterceptor {started.complete(Unit);release.await();throw IOException("cancelled")}.build()
        GitHubTransport(client).use { transport ->
            try {
                val job=launch {transport.get("/user/583231")};withTimeout(5000){started.await()}
                job.cancelAndJoin();assertTrue(client.dispatcher.runningCalls().all {it.isCanceled()})
            } finally {release.countDown()}
        }
    }
    @Test fun `close rejects new work immediately and eventually cancels actual pending calls`() = runBlocking<Unit> {
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val client=OkHttpClient.Builder().addInterceptor {
            entered.countDown();release.await();throw IOException("public test request released")
        }.build()
        val transport=GitHubTransport(client)
        val pending=async(Dispatchers.Default) {transport.get("/users/octocat")}
        try {
            assertTrue(withContext(Dispatchers.IO) {entered.await(5,java.util.concurrent.TimeUnit.SECONDS)})
            transport.close();transport.close()
            assertFailsWith<IllegalStateException> {transport.get("/users/octocat")}
            withTimeout(5000) {
                while(!client.dispatcher.executorService.isShutdown || client.dispatcher.runningCalls().any {!it.isCanceled()}) delay(10)
            }
            release.countDown();withTimeout(5000) {pending.await()}
            assertEquals(0,client.connectionPool.connectionCount())
        } finally {release.countDown();pending.cancelAndJoin();transport.close()}
    }
    @Test fun `stream without content length is bounded and read failures close the response`() = runBlocking<Unit> {
        var fail=false;var closed=false
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val source=object : Source {
                val bytes=Buffer().writeUtf8("x".repeat(MAX_BODY+1))
                override fun read(sink:Buffer,byteCount:Long):Long {if(fail) throw IOException("read failure");return bytes.read(sink,byteCount)}
                override fun timeout()=Timeout.NONE
                override fun close() {closed=true}
            }.buffer()
            val response=object : ResponseBody() {
                override fun contentType():MediaType?=null
                override fun contentLength()=-1L
                override fun source()=source
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("test").body(response).build()
        }.build()
        GitHubTransport(client).use { transport ->
            assertEquals(0,transport.get("/user/583231").code);assertTrue(closed)
            fail=true;closed=false;assertEquals(503,transport.get("/user/583231").code);assertTrue(closed)
        }
        GitHubProfileAdapter().use { assertTrue(it.accepts(target,scan)) }
    }
}
