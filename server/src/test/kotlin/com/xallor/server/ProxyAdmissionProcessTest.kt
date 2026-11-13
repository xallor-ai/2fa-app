package com.xallor.server

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.*
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import java.util.concurrent.*
import kotlin.test.*

/** Actual source-bound TCP clients -> real loopback proxy -> installed production JVM. */
class ProxyAdmissionProcessTest {
    @TempDir lateinit var directory:Path
    @Test fun `default and nontrusted peers cannot bypass socket budget by rotating headers`() {
        for((name,environment) in listOf("default" to emptyMap(),"untrusted" to mapOf(
            "XALLOR_TRUST_TLS_PROXY" to "true","XALLOR_CLIENT_IP_PROXIES" to "192.0.2.200"))) {
            val secret=directory.resolve("$name.secret");Files.write(secret,ByteArray(32) {29})
            SmtpInbox().use {smtp -> DistributionServerProcess(directory.resolve("$name.db"),secret,smtp.port,environment).use { main ->
                val api=main.ready();val client=HttpClient.newHttpClient()
                val started=System.nanoTime()
                fun send(n:Int)=client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${api.port}/health"))
                    .timeout(Duration.ofSeconds(5)).header("X-Real-IP","198.51.100.$n")
                    .header("X-Forwarded-For","203.0.113.$n").header("Forwarded","for=192.0.2.$n").GET().build(),HttpResponse.BodyHandlers.ofString())
                repeat(119) {assertEquals(200,send(it).statusCode())}
                for(i in 120..122) {val rejected=send(i);assertEquals(429,rejected.statusCode());assertEquals("no-store",rejected.headers().firstValue("cache-control").orElse(""))}
                assertTrue(System.nanoTime()-started<TimeUnit.SECONDS.toNanos(60))
            }}
        }
    }
    @Test fun `trusted malformed and duplicate identities fail over real HTTP while missing header health works`() {
        val secret=directory.resolve("invalid.secret");Files.write(secret,ByteArray(32) {29})
        SmtpInbox().use {smtp -> DistributionServerProcess(directory.resolve("invalid.db"),secret,smtp.port,mapOf(
            "XALLOR_TRUST_TLS_PROXY" to "true","XALLOR_CLIENT_IP_PROXIES" to "127.0.0.1")).use {main ->
            val api=main.ready();val client=HttpClient.newHttpClient()
            for(values in listOf(listOf("localhost"),listOf("192.0.2.1, 192.0.2.2"),listOf("[::1]"),listOf("fe80::1%eth0"),listOf("192.0.2.1","192.0.2.2"))) {
                val request=HttpRequest.newBuilder(URI("http://127.0.0.1:${api.port}/health")).timeout(Duration.ofSeconds(5))
                values.forEach {request.header("X-Real-IP",it)}
                val rejected=client.send(request.GET().build(),HttpResponse.BodyHandlers.ofString())
                assertEquals(400,rejected.statusCode());assertTrue(rejected.body().contains("invalid_client_address"))
                assertEquals("no-store",rejected.headers().firstValue("cache-control").orElse(""))
            }
            api.raw("GET","/health").ok()
        }}
    }
    @Test fun `trusted proxy separates real client socket budgets and overwrites client supplied identity`() {
        val secret=directory.resolve("public.secret");Files.write(secret,ByteArray(32) {29})
        SmtpInbox().use { smtp ->
            DistributionServerProcess(directory.resolve("proxy.db"),secret,smtp.port,mapOf(
                "XALLOR_TRUST_TLS_PROXY" to "true","XALLOR_CLIENT_IP_PROXIES" to "127.0.0.1")).use { main ->
                val api=main.ready()
                // The proxy derives identity from its TCP peer, never an incoming forwarding header.
                val pool=Executors.newFixedThreadPool(2)
                val proxy=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
                val peers=ConcurrentHashMap.newKeySet<String>()
                val client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
                proxy.executor=pool
                proxy.createContext("/health") { exchange ->
                    try {
                        val peer=exchange.remoteAddress.address.hostAddress;peers.add(peer)
                        val reply=client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${api.port}/health"))
                            .timeout(Duration.ofSeconds(5)).header("X-Real-IP",peer).GET().build(),HttpResponse.BodyHandlers.ofByteArray())
                        exchange.sendResponseHeaders(reply.statusCode(),reply.body().size.toLong())
                        exchange.responseBody.use {it.write(reply.body())}
                    } finally {exchange.close()}
                }
                proxy.start()
                try {
                    fun request(source:String):Int=Socket().use { socket ->
                        socket.bind(InetSocketAddress(source,0));socket.connect(proxy.address,5000);socket.soTimeout=5000
                        socket.getOutputStream().write("GET /health HTTP/1.1\r\nHost: localhost\r\nX-Real-IP: 198.51.100.99\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        val response=socket.getInputStream().bufferedReader(Charsets.US_ASCII).use {it.readText()}
                        response.lineSequence().first().split(' ')[1].toInt()
                    }
                    val started=System.nanoTime()
                    repeat(70) {assertEquals(200,request("127.0.0.2"))}
                    repeat(70) {assertEquals(200,request("127.0.0.3"))}
                    repeat(50) {assertEquals(200,request("127.0.0.2"))}
                    assertEquals(429,request("127.0.0.2"))
                    assertEquals(200,request("127.0.0.3"))
                    assertEquals(setOf("127.0.0.2","127.0.0.3"),peers)
                    assertTrue(System.nanoTime()-started<TimeUnit.SECONDS.toNanos(60))
                } finally {proxy.stop(0);pool.shutdownNow();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS))}
            }
        }
    }
}
