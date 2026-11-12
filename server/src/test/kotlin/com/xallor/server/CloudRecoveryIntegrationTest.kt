package com.xallor.server

import com.xallor.client.*
import com.xallor.account.AccountLocalCodec
import com.xallor.crypto.Envelope
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.*
import kotlin.test.*

/** Actual production HTTP/CIO/SQLite/SMTP and cryptography. No old device key or session fixture injection. */
class CloudRecoveryIntegrationTest {
    @TempDir lateinit var directory: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun source(alias: String = "cloud-restored") = SyncDocument(VaultDocument(
        listOf(TokenEntry("GitHub", "original-label", SecretBytes(ByteArray(20) { 31 }), OtpParameters(OtpAlgorithm.SHA512, 8, 45),
            id(1), alias, id(2), "github")), listOf(TokenGroup(id(2), "Recovered"))), setOf(id(3)))
    private fun upload(api: AccountClient, user: TestAccount, document: SyncDocument) {
        val access = user.session.accessToken
        val scope = user.session.account.scope
        val head = api.syncHead(access, scope).execute()
        val proof = user.enrollment.vaultKey.managementProof().use { it.useBytes(WireBytes::encode) }
        api.authorizeSync(access, SyncAuthorize(head.version.generation, head.version.epoch, proof), scope).execute()
        api.writeSnapshot(access, SyncEncryption.prepare(document, user.enrollment.vaultKey, head.version), scope).execute()
    }
    private fun withServer(block: (ServiceFixture, XallorServer, AccountEndpoint, AccountClient, TestAccount) -> Unit) {
        ServiceFixture(directory).use { fixture -> XallorServer(fixture.service).use { server ->
            val port = server.start()
            val endpoint = AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")
            register(ApiClient(port), fixture.inbox, "cloud-recovery@example.test").use { user ->
                AccountClient(endpoint).use { api -> block(fixture, server, endpoint, api, user) }
            }
        } }
    }
    private fun assertDocument(preview: CloudRecoveryPreview, expectedAlias: String = "cloud-restored") {
        preview.copySnapshot().use { doc ->
            val token = doc.vault.entries.single()
            assertEquals("original-label", token.accountLabel); assertEquals(expectedAlias, token.displayAccount)
            assertEquals(OtpParameters(OtpAlgorithm.SHA512, 8, 45), token.parameters)
            assertEquals("github", token.iconId); assertEquals("Recovered", doc.vault.groups.single().name)
            assertEquals(setOf(id(3)), doc.deletedGroups)
            token.secret.useBytes { assertContentEquals(ByteArray(20) { 31 }, it) }
        }
    }

    @Test fun `password preview preserves full metadata and independent account material without changing cloud`() = withServer { f, _, endpoint, api, user ->
        source().use { upload(api, user, it) }
        val original = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
        CloudRecoveryClient(endpoint, f.clock::get).use { recovery ->
            val password = ServiceFixture.PASSWORD.toCharArray()
            val preview = recovery.recoverPassword(" CLOUD-RECOVERY@example.test ", password)
            assertTrue(password.all { it == '\u0000' }); assertDocument(preview)
            recovery.requireCurrent(preview)
            val account = preview.copyAccount()
            try {
                assertEquals(endpoint.origin, account.origin); assertEquals(user.email, account.session!!.account.email)
                assertTrue(account.syncEnabled); assertNull(account.recovery)
                preview.close()
                assertFailsWith<IllegalStateException> { preview.copySnapshot() }
                assertFailsWith<IllegalStateException> { preview.copyAccount() }
                SyncEncryption.open(original, account.root!!).use { assertEquals("cloud-restored", it.vault.entries.single().displayAccount) }
            } finally { preview.close(); account.close() }
            assertEquals(original, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())
            assertEquals("CloudRecoveryClient([REDACTED])", recovery.toString())
        }
    }

    @Test fun `cloud replacement reopens credentials and exact baseline then syncs without recreating cloud`() = withServer { f, _, endpoint, api, user ->
        verifyReplacement(f, endpoint, api, user, false)
    }

    @Test fun `damaged selector cloud recovery retains original record and continues real synchronization`() = withServer { f, _, endpoint, api, user ->
        verifyReplacement(f, endpoint, api, user, true)
    }

    private fun verifyReplacement(f: ServiceFixture, endpoint: AccountEndpoint, api: AccountClient, user: TestAccount, damaged: Boolean) {
        source().use { upload(api, user, it) }
        val original = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
        val localRoot = directory.resolve("device")
        val oldKey = ByteArray(32) { 1 }; val newKey = ByteArray(32) { 2 }; val wrapperKey = ByteArray(32) { 3 }
        LocalVaultRepository(localRoot, oldKey).use { vault ->
            vault.initialize(); source("retained-old").use { doc -> vault.updateLocal { doc.vault.copyOwned() } }
        }
        Files.write(localRoot.resolve("account.bin"), byteArrayOf(11, 22))
        val oldCipher = Files.readAllBytes(localRoot.resolve("vault-state/state.bin"))
        val damagedRecord = "public damaged selector fixture".toByteArray()
        val repair = if (damaged) {
            Files.write(localRoot.resolve("active-vault"), damagedRecord)
            assertFails { VaultLocations(localRoot).current() }
            VaultLocations(localRoot).captureDamagedSelection()
        } else null
        CloudRecoveryClient(endpoint, f.clock::get).use { recovery ->
            recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()).use { preview ->
                recovery.requireCurrent(preview)
                preview.copySnapshot().use { doc -> preview.copyAccount().use { account ->
                    VaultReplacement.prepareCloud(VaultLocations(localRoot), doc, preview.head, account, newKey, recoveryPoint = repair).use { replacement ->
                        if (damaged) assertContentEquals(damagedRecord, Files.readAllBytes(localRoot.resolve("active-vault")))
                        // Desktop crypto fixture only: Android must independently verify its Keystore wrapper.
                        Files.write(replacement.directory.resolve("key-envelope.json"), Envelope.seal(newKey, wrapperKey, "test:recovery"))
                        replacement.commit(newKey, { path ->
                            val decoded = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), wrapperKey, "test:recovery")
                            try { assertContentEquals(newKey, decoded) } finally { decoded.fill(0) }
                        })
                    }
                } }
            }
        }
        // All preview/client/account instances have closed. Reopen ONLY the selected ciphertext.
        val selected = VaultLocations(localRoot).current().directory
        assertNotEquals(localRoot, selected)
        if (damaged) assertContentEquals("XALLOR-RETAINED-SELECTOR-1\n".toByteArray() + byteArrayOf(1) + damagedRecord,
            Files.readAllBytes(selected.resolve("retained-selection.bin")))
        EncryptedFileStore(selected.resolve("account.bin"), newKey, "xallor:account-local:v1").use { store -> store.inspect { raw ->
            AccountLocalCodec.decode(raw!!).use { account ->
                assertEquals(endpoint.origin, account.origin); assertTrue(account.syncEnabled)
                AccountClient(endpoint).use { restoredClient ->
                    val remote = AccountSyncRemote(restoredClient, account.session!!.account.scope, { account.session!!.accessToken })
                    LocalVaultRepository(selected, newKey).use { vault ->
                        vault.initialize()
                        val runner = SyncRunner(vault.journal, account.root!!, remote, { VaultTime(f.clock.get(), 0, "restored") })
                        assertEquals(SyncRunResult.UP_TO_DATE, runner.run())
                        assertEquals(original, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())
                        vault.journal.readBase(vault.journal.acquire()).use { assertEquals(setOf(id(3)), it.deletedGroups) }

                        // A real remote update after commit must download using the saved baseline, without a redundant upload.
                        source("changed-after-restore").use { upload(api, user, it) }
                        val changed = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
                        assertEquals(SyncRunResult.UP_TO_DATE, runner.run())
                        vault.readLocal().use { assertEquals("changed-after-restore", it.entries.single().displayAccount) }
                        assertEquals(changed, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())

                        // The same restored credential/root can upload a genuine local edit.
                        source("edited-on-restored-device").use { doc -> vault.updateLocal { doc.vault.copyOwned() } }
                        assertEquals(SyncRunResult.UP_TO_DATE, runner.run())
                        val uploaded = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
                        assertEquals(changed.head.version.revision + 1, uploaded.head.version.revision)
                        SyncEncryption.open(uploaded, user.enrollment.vaultKey).use { doc ->
                            assertEquals("edited-on-restored-device", doc.vault.entries.single().displayAccount)
                            assertEquals(setOf(id(3)), doc.deletedGroups)
                        }
                    }
                }
            }
        } }
        assertContentEquals(oldCipher, Files.readAllBytes(localRoot.resolve("vault-state/state.bin")))
        assertContentEquals(byteArrayOf(11, 22), Files.readAllBytes(localRoot.resolve("account.bin")))
    }

    @Test fun `SMTP identity alone cannot decrypt and wrong recovery secret can retry without another code`() = withServer { f, _, endpoint, api, user ->
        source().use { upload(api, user, it) }
        val original = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
        CloudRecoveryClient(endpoint, f.clock::get).use { recovery ->
            val missingLogin = user.enrollment.recoveryKey.export()
            assertFailsWith<IllegalStateException> { recovery.recoverAfterEmail(missingLogin, true) }
            assertTrue(missingLogin.all { it == '\u0000' })
            recovery.requestEmailCode(user.email)
            val code = f.inbox.receive().code
            assertFailsWith<IllegalArgumentException> { recovery.loginEmail("another@example.test", code) }
            assertEquals(user.session.account.scope, recovery.loginEmail(user.email, code).scope)
            val wrong = com.xallor.account.RecoveryKey.generate().use { it.export() }
            assertFails { recovery.recoverAfterEmail(wrong, true) }
            assertTrue(wrong.all { it == '\u0000' })
            val secret = user.enrollment.recoveryKey.export()
            recovery.recoverAfterEmail(secret, true).use { preview ->
                assertDocument(preview); recovery.requireCurrent(preview)
                preview.copyAccount().use { assertNotNull(it.recovery); assertNotNull(it.root) }
                assertEquals("CloudRecoveryPreview([REDACTED])", preview.toString())
            }
            assertTrue(secret.all { it == '\u0000' })
            val password = ServiceFixture.PASSWORD.toCharArray()
            recovery.recoverAfterEmail(password, false).use { assertDocument(it) }
            assertTrue(password.all { it == '\u0000' })
            assertEquals(original, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())
        }
    }

    @Test fun `missing empty and corrupt copies never produce a recovery preview or modify server state`() = withServer { f, _, endpoint, api, user ->
        CloudRecoveryClient(endpoint, f.clock::get).use { recovery ->
            assertFailsWith<NoCloudRecoveryDataException> { recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()) }
            SyncDocument(VaultDocument()).use { upload(api, user, it) }
            assertFailsWith<NoCloudRecoveryDataException> { recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()) }
            source().use { doc ->
                val head = api.syncHead(user.session.accessToken, user.session.account.scope).execute()
                val valid = SyncEncryption.prepare(doc, user.enrollment.vaultKey, head.version)
                val bytes = SyncPayload.decode(valid.ciphertext)
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
                try { api.writeSnapshot(user.session.accessToken, valid.copy(ciphertext = SyncPayload.encode(bytes)), head.scope).execute() }
                finally { bytes.fill(0) }
            }
            val corrupt = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
            assertFails { recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()) }
            val wrong = "public invalid password".toCharArray()
            assertFailsWith<AccountClientException> { recovery.recoverPassword(user.email, wrong) }
            assertTrue(wrong.all { it == '\u0000' })
            assertEquals(corrupt, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())
        }
    }

    @Test fun `preview rejects remote changes clears foreign clients and later login contexts`() = withServer { f, _, endpoint, api, user ->
        source().use { upload(api, user, it) }
        CloudRecoveryClient(endpoint, f.clock::get).use { recovery ->
            recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()).use { preview ->
                CloudRecoveryClient(endpoint, f.clock::get).use { other ->
                    assertFailsWith<IllegalStateException> { other.requireCurrent(preview) }
                }
                source("remote-edited").use { upload(api, user, it) }
                assertFailsWith<CloudRecoveryChangedException> { recovery.requireCurrent(preview) }
                recovery.requestEmailCode(user.email); f.inbox.receive()
                assertFailsWith<IllegalStateException> { recovery.requireCurrent(preview) }
            }
            recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()).use { preview ->
                val proof = user.enrollment.vaultKey.managementProof().use { it.useBytes(WireBytes::encode) }
                api.clearSync(user.session.accessToken, SyncClear(preview.head.version, UUID.randomUUID().toString(), proof), preview.head.scope).execute()
                assertFailsWith<CloudRecoveryChangedException> { recovery.requireCurrent(preview) }
            }
            val cleared = api.syncHead(user.session.accessToken, user.session.account.scope).execute()
            assertFailsWith<NoCloudRecoveryDataException> { recovery.recoverPassword(user.email, ServiceFixture.PASSWORD.toCharArray()) }
            assertEquals(cleared, api.syncHead(user.session.accessToken, user.session.account.scope).execute())
        }
    }

    @Test fun `closed client cancels real held response rejects late preview and clears owned password`() = withServer { f, _, endpoint, api, user ->
        source().use { upload(api, user, it) }
        val before = api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute()
        val port = java.net.URI(endpoint.origin).port
        HeldHeadProxy(port).use { held ->
            val recovery = CloudRecoveryClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${held.port}"), f.clock::get)
            val executor = Executors.newSingleThreadExecutor()
            val password = ServiceFixture.PASSWORD.toCharArray()
            try {
                held.arm()
                val work = executor.submit<CloudRecoveryPreview> { recovery.recoverPassword(user.email, password) }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                while (!held.status().getValue("prepared").jsonPrimitive.boolean && System.nanoTime() < deadline) Thread.sleep(25)
                assertTrue(held.status().getValue("prepared").jsonPrimitive.boolean)
                assertEquals(200, held.status().getValue("upstreamStatus").jsonPrimitive.int)
                assertFailsWith<IllegalStateException> { recovery.requestEmailCode(user.email) }
                recovery.close(); held.release()
                val failure = assertFailsWith<ExecutionException> { work.get(10, TimeUnit.SECONDS).use { fail("Late result escaped") } }
                assertIs<CancellationException>(failure.cause)
                assertTrue(password.all { it == '\u0000' })
                val next = ServiceFixture.PASSWORD.toCharArray()
                assertFailsWith<CancellationException> { recovery.recoverPassword(user.email, next) }
                assertTrue(next.all { it == '\u0000' })
                assertEquals(before, api.syncSnapshot(user.session.accessToken, user.session.account.scope).execute())
            } finally { recovery.close(); held.release(); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)) }
        }
    }
}
