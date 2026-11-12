package com.xallor.app

import com.sun.net.httpserver.HttpServer
import com.xallor.account.*
import com.xallor.app.account.*
import com.xallor.client.*
import com.xallor.crypto.Envelope
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import java.io.Closeable
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.*

/** Real HTTP/crypto lifecycle fixtures, not real backend authentication or Android Keystore evidence. */
class CloudRecoveryControllerTest {
    @TempDir lateinit var directory: Path
    private class Fixture : Closeable {
        val password = "public recovery controller password"
        val scope = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val enrollment = AccountKeys.enroll(scope, password.toCharArray())
        val email = "recovery@example.test"
        val token = WireBytes.encode(ByteArray(32) { 1 })
        val session = SessionReply(token, token, 100000, 200000, AccountInfo(scope, email, "Fixture", 1))
        var head = SyncHead(scope, SyncVersion(UUID.randomUUID().toString(), 1, 1), true)
        val snapshot = SyncDocument(VaultDocument(listOf(TokenEntry("GitHub", "restored-user", SecretBytes(ByteArray(20) { 9 }))))).use {
            SyncSnapshot(head, SyncEncryption.prepare(it, enrollment.vaultKey, head.version.copy(revision = 0)).ciphertext)
        }
        val paths = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var holdHead = false
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            this.executor = this@Fixture.executor
            createContext("/") { exchange ->
                val path = exchange.requestURI.path; paths += path
                try {
                    val text = when (path) {
                        "/v1/auth/parameters" -> AuthJson.json.encodeToString(LoginParameters(scope, enrollment.bundle.password))
                        "/v1/auth/password" -> AuthJson.json.encodeToString(session)
                        "/v1/account/keys" -> AuthJson.json.encodeToString(KeyBundleReply(1, enrollment.bundle))
                        "/v1/auth/email/start" -> AuthJson.json.encodeToString(ChallengeReply(scope.accountId, 10000))
                        "/v1/auth/email/verify" -> AuthJson.json.encodeToString(EmailVerified(session = session))
                        "/v1/sync/head" -> {
                            if (holdHead) { entered.countDown(); check(release.await(30, TimeUnit.SECONDS)) }
                            AuthJson.json.encodeToString(head)
                        }
                        "/v1/sync/snapshot" -> AuthJson.json.encodeToString(snapshot)
                        else -> error("Unexpected request")
                    }
                    val bytes = text.toByteArray(); exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
                } catch (_: java.io.IOException) { /* Cancelled client. */ }
                finally { exchange.close() }
            }
            start()
        }
        fun client() = CloudRecoveryClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.address.port}")) { 1000 }
        override fun close() {
            release.countDown(); server.stop(0); executor.shutdownNow()
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)); enrollment.close()
        }
    }
    private suspend fun idle(controller: CloudRecoveryController) = withTimeout(30000) {
        while (controller.state.value.busy) delay(10)
    }
    private suspend fun loaded(controller: CloudRecoveryController, f: Fixture) {
        val chars = f.password.toCharArray(); controller.password(f.email, chars); idle(controller)
        assertEquals(RecoveryStep.PREVIEW, controller.state.value.step, controller.state.value.error)
        assertEquals("restored-user", controller.state.value.rows.single().account)
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test fun passwordPreviewTransfersToEncryptedStagingWithSyncPreferenceAndClosesOnLeave() = runBlocking {
        Fixture().use { f -> CloudRecoveryController(this, f::client).use { controller ->
            loaded(controller, f); controller.setSync(false)
            val key = ByteArray(32) { 4 }; val wrapper = ByteArray(32) { 5 }
            var staged: VaultReplacement? = null
            controller.prepare(VaultLocations(directory), key, VaultLocations(directory).current()) { staged = it }
            checkNotNull(staged).use { replacement ->
                controller.close()
                assertTrue(controller.state.value.rows.isEmpty()); assertEquals(RecoveryStep.PASSWORD, controller.state.value.step)
                Files.write(replacement.directory.resolve("key-envelope.json"), Envelope.seal(key, wrapper, "test:wrapper"))
                replacement.commit(key, { path ->
                    val decoded = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), wrapper, "test:wrapper")
                    try { assertArrayEquals(key, decoded) } finally { decoded.fill(0) }
                })
                EncryptedFileStore(replacement.directory.resolve("account.bin"), key, "xallor:account-local:v1").use { store -> store.inspect { raw ->
                    AccountLocalCodec.decode(raw!!).use { assertFalse(it.syncEnabled); assertNotNull(it.root) }
                } }
                LocalVaultRepository(replacement.directory, key).use { vault ->
                    vault.initialize(); assertFalse(vault.journal.status().enabled)
                    vault.readLocal().use { assertEquals("restored-user", it.entries.single().accountLabel) }
                }
            }
        } }
    }

    @Test fun emailIdentityNeedsSeparateSecretAndInvalidSecretCanRetry() = runBlocking {
        Fixture().use { f -> CloudRecoveryController(this, f::client).use { c ->
            c.navigate(RecoveryStep.EMAIL); c.sendCode(f.email); idle(c); assertTrue(c.state.value.codeSent)
            c.verifyCode("wrong@example.test", "123456"); idle(c)
            assertEquals(RecoveryStep.EMAIL, c.state.value.step); assertNotNull(c.state.value.error)
            c.verifyCode(f.email, "123456"); idle(c)
            assertEquals(RecoveryStep.UNLOCK, c.state.value.step)
            assertFalse(f.paths.contains("/v1/sync/snapshot"))
            val wrong = "wrong recovery key".toCharArray(); c.decrypt(wrong, true); idle(c)
            assertEquals(RecoveryStep.UNLOCK, c.state.value.step); assertTrue(wrong.all { it == '\u0000' })
            val secret = f.enrollment.recoveryKey.export(); c.decrypt(secret, true); idle(c)
            assertEquals(RecoveryStep.PREVIEW, c.state.value.step); assertTrue(secret.all { it == '\u0000' })
            c.navigate(RecoveryStep.PASSWORD); assertTrue(c.state.value.rows.isEmpty())
        } }
    }

    @Test fun explicitDamagedSelectionStagesCloudWithoutRepairingPointerBeforeCommit() = runBlocking {
        Fixture().use { f -> CloudRecoveryController(this, f::client).use { c ->
            val raw = "invalid-selection-fixture".toByteArray()
            Files.write(directory.resolve("active-vault"), raw)
            val locations = VaultLocations(directory)
            val point = locations.captureDamagedSelection()
            loaded(c, f)
            var staged: VaultReplacement? = null
            try {
                c.prepare(locations, ByteArray(32) { 4 }, null, point) { staged = it }
                assertNotNull(staged)
                assertArrayEquals(raw, Files.readAllBytes(directory.resolve("active-vault")))
                assertTrue(runCatching { locations.current() }.isFailure)
                assertTrue(Files.isRegularFile(staged!!.directory.resolve("account.bin")))
            } finally { staged?.close() }
        } }
    }

    @Test fun closeDuringHeldReadRejectsLatePreviewAndBusyInputIsCleared() = runBlocking {
        Fixture().use { f -> CloudRecoveryController(this, f::client).use { c ->
            f.holdHead = true
            val password = f.password.toCharArray(); c.password(f.email, password)
            withTimeout(30000) { while (f.entered.count != 0L) delay(10) }
            val other = f.password.toCharArray(); c.password(f.email, other)
            assertTrue(other.all { it == '\u0000' }); assertTrue(c.state.value.busy)
            val oldEpoch = c.state.value.epoch; c.close(); f.release.countDown()
            withTimeout(30000) { while (password.any { it != '\u0000' }) delay(10) }
            assertTrue(c.state.value.epoch > oldEpoch); assertFalse(c.state.value.busy); assertTrue(c.state.value.rows.isEmpty())
            f.holdHead = false; loaded(c, f) // Fresh connection remains usable; old result cannot overwrite it.
        } }
    }

    @Test fun stalePreviewCannotAllocateOrReachReceiver() = runBlocking {
        Fixture().use { f -> CloudRecoveryController(this, f::client).use { c ->
            loaded(c, f); f.head = f.head.copy(version = f.head.version.copy(revision = 2))
            var received = false
            val failure = try {
                c.prepare(VaultLocations(directory), ByteArray(32), VaultLocations(directory).current()) { received = true; it.close() }
                null
            } catch (e: Exception) { e }
            assertTrue(failure is CloudRecoveryChangedException)
            c.submissionFailed(checkNotNull(failure)); assertFalse(received)
            assertFalse(Files.exists(directory.resolve("vault-generations")))
            assertEquals(RecoveryStep.PASSWORD, c.state.value.step); assertTrue(c.state.value.rows.isEmpty())
        } }
    }

    @Test fun wrongRouteCancelledScopeAndUnconfiguredEndpointEraseInputsWithoutNetwork() = runBlocking {
        CloudRecoveryController(this) { error("unconfigured") }.use { c ->
            val input = "public secret".toCharArray(); c.password("x@example.test", input)
            assertTrue(input.all { it == '\u0000' }); assertNotNull(c.state.value.error); assertFalse(c.state.value.busy)
            c.navigate(RecoveryStep.EMAIL)
            val rejected = "public secret".toCharArray(); c.password("x@example.test", rejected)
            assertTrue(rejected.all { it == '\u0000' })
        }
        val stopped = CoroutineScope(coroutineContext + Job().apply { cancel() })
        CloudRecoveryController(stopped) { error("Must not connect") }.use { c ->
            val rejected = "public secret".toCharArray(); c.password("x@example.test", rejected)
            assertTrue(rejected.all { it == '\u0000' }); assertFalse(c.state.value.busy)
        }
    }
}
