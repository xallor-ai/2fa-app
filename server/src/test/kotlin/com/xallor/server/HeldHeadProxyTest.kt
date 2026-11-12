package com.xallor.server

import kotlinx.serialization.json.*
import com.xallor.protocol.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.*

class HeldHeadProxyTest {
    @TempDir lateinit var directory: Path
    @Test fun `request entry exists before incomplete body or upstream response`() {
        ServiceFixture(directory).use {fixture ->XallorServer(fixture.service).use {backend ->
            val port=backend.start()
            HeldHeadProxy(port).use {proxy ->java.net.Socket("127.0.0.1",proxy.port).use {socket ->
                socket.soTimeout=10000
                socket.getOutputStream().apply {write("POST /v1/sync/authorize HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1\r\nConnection: close\r\n\r\n".toByteArray());flush()}
                val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
                while(proxy.audit().getValue("lastRequestSequence").jsonPrimitive.long==0L && System.nanoTime()<deadline) Thread.sleep(10)
                val entered=proxy.audit();assertEquals(1L,entered.getValue("lastRequestSequence").jsonPrimitive.long)
                assertTrue(entered.getValue("events").jsonArray.isEmpty())
                assertEquals(setOf("sequence","method","path"),entered.getValue("requests").jsonArray.single().jsonObject.keys)
                socket.getOutputStream().apply {write(byteArrayOf(120));flush()}
                assertTrue(socket.getInputStream().bufferedReader().readText().contains("401"))
            }}
        }}
    }
    @Test fun `failed upstream request still has entry with no completed upstream audit`() {
        val unavailable=java.net.ServerSocket(0).use {it.localPort}
        HeldHeadProxy(unavailable).use {proxy ->
            val response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:${proxy.port}/v1/sync/head")).GET().build(),HttpResponse.BodyHandlers.ofString())
            assertEquals(502,response.statusCode())
            val audit=proxy.audit();assertEquals(1L,audit.getValue("lastRequestSequence").jsonPrimitive.long)
            assertTrue(audit.getValue("events").jsonArray.isEmpty());assertEquals(1,audit.getValue("requests").jsonArray.size)
        }
    }
    @Test fun `write gate holds actual committed receipt and identical retry advances revision once`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { backend ->
            val port=backend.start()
            register(ApiClient(port),fixture.inbox,"gate-write@example.test").use { user -> HeldHeadProxy(port).use { proxy ->
                val api=ApiClient(port);val access=user.session.accessToken
                val head=AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=access).ok())
                val proof=user.enrollment.vaultKey.managementProof().use {it.useBytes(WireBytes::encode)}
                api.json("POST","/v1/sync/authorize",SyncAuthorize(head.version.generation,head.version.epoch,proof),access).ok()
                val write=SyncWrite(head.version,java.util.UUID.randomUUID().toString(),
                    SyncPayload.encode(user.enrollment.vaultKey.sealSnapshot("public write-gate fixture".toByteArray(),head.version.epoch,1)))
                val body=AuthJson.json.encodeToString(SyncWrite.serializer(),write)
                val client=HttpClient.newHttpClient()
                fun request()=HttpRequest.newBuilder(URI.create("http://127.0.0.1:${proxy.port}/v1/sync/snapshot"))
                    .header("Authorization","Bearer $access").header("Content-Type","application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body)).build()
                proxy.arm("write")
                val response=client.sendAsync(request(),HttpResponse.BodyHandlers.ofString())
                try {
                    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
                    while(!proxy.status().getValue("prepared").jsonPrimitive.boolean && System.nanoTime()<deadline) Thread.sleep(10)
                    val prepared=proxy.status()
                    assertTrue(prepared.getValue("prepared").jsonPrimitive.boolean)
                    assertEquals(200,prepared.getValue("upstreamStatus").jsonPrimitive.int)
                    assertEquals(write.operationId,prepared.getValue("operationId").jsonPrimitive.content)
                    assertFalse(response.isDone);assertFalse(prepared.getValue("downstreamWritten").jsonPrimitive.boolean)
                    val actual=AuthJson.json.decodeFromString<SyncSnapshot>(api.raw("GET","/v1/sync/snapshot",token=access).ok())
                    assertEquals(write.ciphertext,actual.ciphertext)
                    assertEquals(1,actual.head.version.revision)
                    assertEquals(AuthJson.json.encodeToJsonElement(SyncHead.serializer(),actual.head),prepared.getValue("head"))
                    val replay=client.send(request(),HttpResponse.BodyHandlers.ofString())
                    assertEquals(200,replay.statusCode())
                    assertEquals(1,AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=access).ok()).version.revision)
                    val events=proxy.audit().getValue("events").jsonArray
                    assertEquals(2,events.size)
                    assertEquals(1,events.map {it.jsonObject.getValue("requestSha256")}.distinct().size)
                    assertTrue(events.all {it.jsonObject.keys==setOf("sequence","method","path","status","error","operationId","requestSha256")})
                } finally {proxy.release()}
                assertEquals(200,response.get(10,TimeUnit.SECONDS).statusCode())
            } }
        } }
    }
    @Test fun `held response comes from real server while unrelated requests still complete`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { backend ->
            val port = backend.start()
            HeldHeadProxy(port).use { proxy ->
                val client = HttpClient.newHttpClient()
                fun request(p: Int, path: String) = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$p$path")).GET().build()
                val direct = client.send(request(port, "/v1/sync/head"), HttpResponse.BodyHandlers.ofString())
                assertEquals(401, direct.statusCode())
                proxy.arm()
                val held = client.sendAsync(request(proxy.port, "/v1/sync/head"), HttpResponse.BodyHandlers.ofString())
                try {
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (!proxy.status().getValue("prepared").jsonPrimitive.boolean && System.nanoTime() < deadline) Thread.sleep(10)
                    assertTrue(proxy.status().getValue("prepared").jsonPrimitive.boolean)
                    assertFalse(held.isDone)
                    assertFailsWith<IllegalStateException> { proxy.arm() }
                    assertEquals(200, client.send(request(proxy.port, "/health"), HttpResponse.BodyHandlers.ofString()).statusCode())
                } finally { proxy.release() }
                val received = held.get(10, TimeUnit.SECONDS)
                assertEquals(direct.statusCode(), received.statusCode()); assertEquals(direct.body(), received.body())
                assertFalse(proxy.status().getValue("timedOut").jsonPrimitive.boolean)
                assertEquals(401,proxy.status().getValue("upstreamStatus").jsonPrimitive.int)
                assertEquals(JsonNull,proxy.status().getValue("head"))
                val audit=proxy.audit().getValue("events").jsonArray
                assertEquals(1,audit.size);assertEquals(401,audit.single().jsonObject.getValue("status").jsonPrimitive.int)
                assertEquals(setOf("sequence","method","path","status","error"),audit.single().jsonObject.keys)
                // Exactly the direct and held requests reached production sync routing.
                assertEquals(2L, backend.syncRequestCount)
            }
        } }
    }

    @Test fun `successful held head records identity timing and completed downstream write`() {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { backend ->
            val port=backend.start()
            register(ApiClient(port),fixture.inbox,"gate-success@example.test").use { user ->
                HeldHeadProxy(port).use { proxy ->
                    val client=HttpClient.newHttpClient()
                    val direct=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/v1/sync/head"))
                        .header("Authorization","Bearer ${user.session.accessToken}").GET().build(),HttpResponse.BodyHandlers.ofString())
                    assertEquals(200,direct.statusCode())
                    proxy.arm();val id=proxy.status().getValue("requestId")
                    val response=client.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:${proxy.port}/v1/sync/head"))
                        .header("Authorization","Bearer ${user.session.accessToken}").GET().build(),HttpResponse.BodyHandlers.ofString())
                    try {
                        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
                        while(!proxy.status().getValue("prepared").jsonPrimitive.boolean && System.nanoTime()<deadline) Thread.sleep(10)
                        val prepared=proxy.status();assertTrue(prepared.getValue("prepared").jsonPrimitive.boolean)
                        assertEquals(Json.parseToJsonElement(direct.body()),prepared.getValue("head"))
                        assertEquals(200,prepared.getValue("upstreamStatus").jsonPrimitive.int)
                        assertFalse(prepared.getValue("downstreamWritten").jsonPrimitive.boolean)
                    } finally {proxy.release()}
                    assertEquals(direct.body(),response.get(10,TimeUnit.SECONDS).body())
                    val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
                    while(!proxy.status().getValue("completed").jsonPrimitive.boolean && System.nanoTime()<deadline) Thread.sleep(10)
                    val delivered=proxy.status();assertEquals(id,delivered.getValue("requestId"))
                    assertTrue(delivered.getValue("completed").jsonPrimitive.boolean)
                    assertTrue(delivered.getValue("downstreamWritten").jsonPrimitive.boolean)
                    assertFalse(delivered.getValue("timedOut").jsonPrimitive.boolean)
                    assertTrue(delivered.getValue("heldMillis").jsonPrimitive.long>=0)
                }
            }
        } }
    }
}
