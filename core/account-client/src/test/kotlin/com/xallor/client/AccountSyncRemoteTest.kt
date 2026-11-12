package com.xallor.client

import com.sun.net.httpserver.HttpServer
import com.xallor.protocol.*
import com.xallor.sync.*
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import kotlin.test.*

class AccountSyncRemoteTest {
    private val scope = AccountScope(UUID(0, 1).toString(), UUID(0, 2).toString())
    private val version = SyncVersion(UUID(0, 3).toString(), 1, 0)
    private val head = SyncHead(scope, version, true)
    private val request = SyncWrite(version, UUID(0, 4).toString(), SyncPayload.encode(ByteArray(58)))
    private val receipt = SyncReceipt(head.copy(version = version.copy(revision = 1)), request.operationId)
    private val access = WireBytes.encode(ByteArray(32) { 5 })

    @Test fun `adapter preserves scope checks obtains access per call and maps only known retry outcomes`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val rejection = AtomicReference<String?>(null)
        val headers = mutableListOf<String>()
        server.executor = executor
        server.createContext("/") { exchange ->
            synchronized(headers) { headers += exchange.requestHeaders.getFirst("Authorization") }
            exchange.requestBody.readAllBytes()
            val error = rejection.get()
            val text = if (error != null) "{\"error\":\"$error\"}" else when (exchange.requestURI.path) {
                "/v1/sync/head", "/v1/sync/authorize" -> AuthJson.json.encodeToString(head)
                else -> if (exchange.requestMethod == "GET") AuthJson.json.encodeToString(SyncSnapshot(head)) else AuthJson.json.encodeToString(receipt)
            }
            val bytes = text.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (error == null) 200 else 409, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }; exchange.close()
        }
        server.start()
        try {
            AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.address.port}")).use { client ->
                val calls = AtomicInteger()
                val remote = AccountSyncRemote(client, scope, { calls.incrementAndGet(); access })
                assertEquals(head, remote.head())
                assertEquals(SyncSnapshot(head), remote.snapshot())
                assertEquals(head, remote.authorize(SyncAuthorize(version.generation, 1, access)))
                assertEquals(receipt, remote.write(request))
                for ((code, expected) in listOf("revision_conflict" to SyncRejection.REVISION,
                    "sync_not_authorized" to SyncRejection.AUTHORIZATION, "sync_epoch_conflict" to SyncRejection.RESET,
                    "sync_confirmation_required" to SyncRejection.RESET, "sync_reauthentication_required" to SyncRejection.RESET)) {
                    rejection.set(code)
                    assertEquals(expected, assertFailsWith<SyncRejectedException> { remote.write(request) }.reason)
                }
                rejection.set("idempotency_conflict")
                assertEquals("idempotency_conflict", assertFailsWith<AccountClientException> { remote.write(request) }.code)
                assertEquals(10, calls.get()); assertEquals(List(10) { "Bearer $access" }, headers)
                // Existing identity validation still runs underneath the adapter.
                rejection.set(null)
                val wrong = AccountSyncRemote(client, scope.copy(accountId = UUID(0, 20).toString()), { access })
                assertEquals(AccountClientException.Kind.PROTOCOL, assertFailsWith<AccountClientException> { wrong.head() }.kind)
            }
        } finally { server.stop(0); executor.shutdownNow() }
    }

    @Test fun `host cancellation prevents network and owned call is closed even if executor fails before execute`() {
        AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:1")).use { client ->
            var retained: AccountCall<*>? = null
            val remote = AccountSyncRemote(client, scope, { access }, object : AccountSyncRemote.Executor {
                override fun <T> execute(call: AccountCall<T>): T {
                    retained = call
                    throw CancellationException("host cancelled")
                }
            })
            assertFailsWith<CancellationException> { remote.head() }
            assertFailsWith<CancellationException> { retained!!.execute() }
        }
    }
}
