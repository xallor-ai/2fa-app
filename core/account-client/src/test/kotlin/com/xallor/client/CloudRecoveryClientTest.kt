package com.xallor.client

import com.sun.net.httpserver.HttpServer
import com.xallor.account.AccountKeys
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.VaultDocument
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import java.io.Closeable
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Protocol/lifetime unit fixtures use real HTTP and AEAD; real account authentication is tested in server integration. */
class CloudRecoveryClientTest {
    private class Fixture : Closeable {
        val password = "public recovery unit password"
        val scope = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val enrollment = AccountKeys.enroll(scope, password.toCharArray())
        val info = AccountInfo(scope, "unit@example.test", "Unit", 1)
        val token = WireBytes.encode(ByteArray(32) { 1 })
        var session = SessionReply(token, token, 100000, 200000, info)
        var keys = KeyBundleReply(1, enrollment.bundle)
        var head = SyncHead(scope, SyncVersion(UUID.randomUUID().toString(), 1, 1), true)
        var snapshot = documentSnapshot(false)
        var onHead: () -> SyncHead = { head }
        val requests = CopyOnWriteArrayList<String>()
        val clock = AtomicLong(1000)
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            this.executor = this@Fixture.executor
            createContext("/") { exchange ->
                val path = exchange.requestURI.path
                requests += exchange.requestMethod + " " + path
                try {
                    val body = when (path) {
                        "/v1/auth/parameters" -> AuthJson.json.encodeToString(LoginParameters(scope, enrollment.bundle.password))
                        "/v1/auth/password" -> AuthJson.json.encodeToString(session)
                        "/v1/account/keys" -> AuthJson.json.encodeToString(keys)
                        "/v1/sync/head" -> AuthJson.json.encodeToString(onHead())
                        "/v1/sync/snapshot" -> AuthJson.json.encodeToString(snapshot)
                        "/v1/auth/email/start" -> AuthJson.json.encodeToString(ChallengeReply(scope.accountId, 10000))
                        "/v1/auth/email/verify" -> AuthJson.json.encodeToString(EmailVerified(session = session))
                        else -> error("Unexpected recovery request")
                    }.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) }
                } catch (_: java.io.IOException) { /* Cancellation may close the actual HTTP connection. */ }
                finally { exchange.close() }
            }
            start()
        }
        val endpoint get() = AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.address.port}")
        fun client() = CloudRecoveryClient(endpoint, clock::get)
        fun documentSnapshot(empty: Boolean): SyncSnapshot = SyncDocument(VaultDocument(if (empty) emptyList() else
            listOf(TokenEntry("GitHub", "unit-user", SecretBytes(ByteArray(20) { 3 }))))).use { document ->
            SyncSnapshot(head, SyncEncryption.prepare(document, enrollment.vaultKey, head.version.copy(revision = 0)).ciphertext)
        }
        override fun close() { server.stop(0); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)); enrollment.close() }
    }

    @Test fun `password preview owns independent copies and close rejects further reads`() = Fixture().use { f ->
        f.client().use { client ->
            val password = f.password.toCharArray()
            val preview = client.recoverPassword(f.info.email, password)
            assertTrue(password.all { it == '\u0000' }); client.requireCurrent(preview)
            client.close()
            assertFailsWith<CancellationException> { client.requireCurrent(preview) }
            // A successfully transferred preview is owned by its caller, not by the network client.
            val doc = preview.copySnapshot(); val account = preview.copyAccount()
            preview.close(); preview.close()
            try {
                assertEquals("unit-user", doc.vault.entries.single().accountLabel)
                SyncEncryption.open(f.snapshot, account.root!!).use { assertEquals(1, it.vault.entries.size) }
                assertEquals(f.endpoint.origin, account.origin)
                assertFailsWith<IllegalStateException> { preview.copySnapshot() }
                assertFailsWith<IllegalStateException> { preview.copyAccount() }
                assertEquals("CloudRecoveryPreview([REDACTED])", preview.toString())
                assertEquals("CloudRecoveryClient([REDACTED])", client.toString())
            } finally { doc.close(); account.close() }
            assertFalse(f.requests.any { it.contains("authorize") || it.startsWith("PUT") || it.startsWith("DELETE") })
        }
    }

    @Test fun `read only cloud reader decrypts a stable snapshot without write or authorize calls`() = Fixture().use { f ->
        CloudVaultReader(f.endpoint).use { reader ->
            reader.read(f.session, f.enrollment.vaultKey).use { snapshot ->
                snapshot.copyDocument().use { document -> assertEquals("unit-user", document.vault.entries.single().accountLabel) }
                snapshot.close()
                assertFailsWith<IllegalStateException> { snapshot.copyDocument() }
                snapshot.close()
            }
        }
        assertFalse(f.requests.any { it.contains("authorize") || it.startsWith("PUT") || it.startsWith("POST /v1/sync/clear") })
        assertEquals("CloudVaultReader([REDACTED])", CloudVaultReader(f.endpoint).also { it.close() }.toString())
    }

    @Test fun `closed or interrupted reader rejects before HTTP and retains caller key ownership`() = Fixture().use { f ->
        CloudVaultReader(f.endpoint).use { reader ->
            Thread.currentThread().interrupt()
            try { assertFailsWith<CancellationException> { reader.read(f.session, f.enrollment.vaultKey) } }
            finally { Thread.interrupted() }
            reader.close()
            assertFailsWith<CancellationException> { reader.read(f.session, f.enrollment.vaultKey) }
        }
        assertTrue(f.requests.isEmpty())
        f.enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { assertEquals(32, it.size) } }
    }

    @Test fun `closing during final head check rejects an unpublished snapshot`(): Unit = Fixture().use { f ->
        val heads = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        CloudVaultReader(f.endpoint).use { reader ->
            f.onHead = {
                if (heads.incrementAndGet() == 2) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                f.head
            }
            try {
                val result = executor.submit<CloudVaultSnapshot> { reader.read(f.session, f.enrollment.vaultKey) }
                assertTrue(entered.await(10, TimeUnit.SECONDS))
                reader.close()
                release.countDown()
                val failure = assertFailsWith<ExecutionException> { result.get(10, TimeUnit.SECONDS).use { error("Closed reader published a snapshot") } }
                assertIs<CancellationException>(failure.cause)
            } finally {
                release.countDown()
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun `published snapshots outlive reader and reject changed cloud heads`(): Unit = Fixture().use { f ->
        CloudVaultReader(f.endpoint).use { reader ->
            reader.read(f.session, f.enrollment.vaultKey).use { snapshot ->
                reader.close()
                snapshot.copyDocument().use { owned ->
                    snapshot.close()
                    owned.vault.entries.single().secret.useBytes { assertTrue(it.all { byte -> byte == 3.toByte() }) }
                }
            }
        }
        val heads = AtomicInteger()
        f.onHead = { if (heads.incrementAndGet() == 1) f.head else f.head.copy(version = f.head.version.copy(revision = 2)) }
        CloudVaultReader(f.endpoint).use { reader ->
            assertFailsWith<IllegalArgumentException> { reader.read(f.session, f.enrollment.vaultKey).use {} }
        }
    }

    @Test fun `email challenge is bound expiring and separate from root decryption`() = Fixture().use { f ->
        f.client().use { client ->
            assertFailsWith<IllegalStateException> { client.loginEmail(f.info.email, "123456") }
            val noSession = f.password.toCharArray()
            assertFailsWith<IllegalStateException> { client.recoverAfterEmail(noSession, false) }
            assertTrue(noSession.all { it == '\u0000' })
            client.requestEmailCode(f.info.email)
            assertFailsWith<IllegalArgumentException> { client.loginEmail("other@example.test", "123456") }
            assertFailsWith<IllegalArgumentException> { client.loginEmail(f.info.email, "abc") }
            f.clock.set(10000)
            assertFailsWith<IllegalArgumentException> { client.loginEmail(f.info.email, "123456") }
            assertFalse(f.requests.any { it.endsWith("email/verify") })
            f.clock.set(1000)
            assertEquals(f.info, client.loginEmail(f.info.email, "123456"))
            assertFalse(f.requests.any { it.endsWith("sync/snapshot") })
            val invalid = "bad recovery key".toCharArray()
            assertFails { client.recoverAfterEmail(invalid, true) }; assertTrue(invalid.all { it == '\u0000' })
            val secret = f.enrollment.recoveryKey.export()
            client.recoverAfterEmail(secret, true).use { preview ->
                preview.copyAccount().use { assertNotNull(it.recovery); assertNotNull(it.root) }
                client.requireCurrent(preview)
            }
            assertTrue(secret.all { it == '\u0000' })
            val password = f.password.toCharArray()
            client.recoverAfterEmail(password, false).use { it.copySnapshot().use { doc -> assertEquals(1, doc.vault.entries.size) } }
            assertTrue(password.all { it == '\u0000' })
        }
    }

    @Test fun `missing disabled empty and corrupted data are rejected without producing an empty replacement`(): Unit = Fixture().use { f ->
        f.client().use { client ->
            val original = f.head
            for (head in listOf(original.copy(enabled = false), original.copy(enabled = false, requiresConfirmation = true),
                original.copy(version = original.version.copy(revision = 0)))) {
                f.head = head
                assertFailsWith<NoCloudRecoveryDataException> { client.recoverPassword(f.info.email, f.password.toCharArray()) }
            }
            f.head = original; f.snapshot = f.documentSnapshot(true)
            assertFailsWith<NoCloudRecoveryDataException> { client.recoverPassword(f.info.email, f.password.toCharArray()) }
            f.snapshot = f.documentSnapshot(false)
            val bytes = SyncPayload.decode(f.snapshot.ciphertext!!)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            f.snapshot = f.snapshot.copy(ciphertext = SyncPayload.encode(bytes)); bytes.fill(0)
            assertFails { client.recoverPassword(f.info.email, f.password.toCharArray()) }
        }
    }

    @Test fun `head changes before or after decode reject preview and stale or foreign preview cannot validate`(): Unit = Fixture().use { f ->
        f.client().use { client ->
            val original = f.head
            f.snapshot = f.snapshot.copy(head = original.copy(version = original.version.copy(revision = 2)))
            assertFailsWith<CloudRecoveryChangedException> { client.recoverPassword(f.info.email, f.password.toCharArray()) }
            f.snapshot = f.documentSnapshot(false)
            var heads = 0
            f.onHead = { if (++heads == 1) original else original.copy(version = original.version.copy(revision = 2)) }
            assertFailsWith<CloudRecoveryChangedException> { client.recoverPassword(f.info.email, f.password.toCharArray()) }
            f.onHead = { f.head }
            client.recoverPassword(f.info.email, f.password.toCharArray()).use { preview ->
                f.client().use { other -> assertFailsWith<IllegalStateException> { other.requireCurrent(preview) } }
                f.head = original.copy(version = original.version.copy(revision = 2))
                assertFailsWith<CloudRecoveryChangedException> { client.requireCurrent(preview) }
                f.head = original
                f.keys = f.keys.copy(bundle = f.keys.bundle.copy(recoveryId = UUID.randomUUID().toString()))
                assertFailsWith<CloudRecoveryChangedException> { client.requireCurrent(preview) }
                client.requestEmailCode(f.info.email)
                assertFailsWith<IllegalStateException> { client.requireCurrent(preview) }
            }
        }
    }

    @Test fun `identity and key revision mismatches fail closed`() = Fixture().use { f ->
        f.client().use { client ->
            f.keys = f.keys.copy(revision = 2)
            assertFailsWith<IllegalArgumentException> { client.recoverPassword(f.info.email, f.password.toCharArray()) }
            f.keys = f.keys.copy(revision = 1)
            client.requestEmailCode(f.info.email)
            f.session = f.session.copy(account = f.info.copy(email = "other@example.test"))
            assertFailsWith<IllegalArgumentException> { client.loginEmail(f.info.email, "123456") }
            assertFalse(f.requests.any { it.endsWith("sync/snapshot") })
        }
    }

    @Test fun `closing while response is held cancels unpublished material and rejects busy operation`() = Fixture().use { f ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        f.onHead = { entered.countDown(); check(release.await(15, TimeUnit.SECONDS)); f.head }
        val worker = Executors.newSingleThreadExecutor()
        val client = f.client()
        val password = f.password.toCharArray()
        try {
            val pending = worker.submit<CloudRecoveryPreview> { client.recoverPassword(f.info.email, password) }
            assertTrue(entered.await(15, TimeUnit.SECONDS))
            val other = f.password.toCharArray()
            assertFailsWith<IllegalStateException> { client.recoverPassword(f.info.email, other) }
            assertTrue(other.all { it == '\u0000' })
            client.close(); release.countDown()
            val failure = assertFailsWith<ExecutionException> { pending.get(10, TimeUnit.SECONDS).use { fail("Cancelled result escaped") } }
            assertIs<CancellationException>(failure.cause)
            assertTrue(password.all { it == '\u0000' })
            val closed = f.password.toCharArray()
            assertFailsWith<CancellationException> { client.recoverPassword(f.info.email, closed) }
            assertTrue(closed.all { it == '\u0000' })
        } finally { release.countDown(); client.close(); worker.shutdownNow(); assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS)) }
    }
}
