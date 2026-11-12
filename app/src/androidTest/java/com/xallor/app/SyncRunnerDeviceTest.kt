package com.xallor.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountKeys
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

/** Real ART runner + encrypted files + HTTP server; two files on ONE device, not two-device UI E2E. */
@RunWith(AndroidJUnit4::class)
class SyncRunnerDeviceTest {
    @Test fun productionRunnerRecoversQueueAndConvergesIndependentFilesOnAndroid() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.xallor.app.debug")
        val input = Json.parseToJsonElement(context.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
        val password = input.getValue("password").jsonPrimitive.content.toCharArray()
        val email = input.getValue("email").jsonPrimitive.content
        val folder = context.noBackupFilesDir.resolve("runner-test-${UUID.randomUUID()}").toPath()
        val keyA = ByteArray(32).also(SecureRandom()::nextBytes)
        val keyB = ByteArray(32).also(SecureRandom()::nextBytes)
        val time = VaultTime(1000, 1000, "runner-device-test")
        fun token(n: Int, alias: String? = null) = TokenEntry("GitHub", "public-runner-$n", SecretBytes(ByteArray(20) { n.toByte() }), id = UUID(0, n.toLong()).toString(), accountAlias = alias)
        try {
            AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${input.getValue("port").jsonPrimitive.int}")).use { client ->
                val parameters = client.parameters(ParametersRequest(email)).execute()
                AccountKeys.derivePassword(parameters.scope, parameters.password, password).use { derived ->
                    fun login() = derived.authenticationMaterial().use { it.useBytes { auth ->
                        client.passwordLogin(PasswordLogin(email, WireBytes.encode(auth)), parameters.scope).execute()
                    } }
                    val session = login(); val secondSession = login()
                    val bundle = client.keys(session.accessToken, parameters.scope).execute().bundle
                    derived.unlock(bundle).use { root ->
                        val remote = AccountSyncRemote(client, parameters.scope, { session.accessToken })
                        var attempted: SyncWrite? = null
                        val lostResponse = object : SyncRemote by remote {
                            override fun write(request: SyncWrite): SyncReceipt {
                                attempted = request
                                remote.write(request)
                                throw IOException("Injected lost acknowledgement")
                            }
                        }
                        SyncJournalStore(folder.resolve("a"), keyA).use { a ->
                            VaultDocument(listOf(token(1))).use(a::initialize); a.bind(parameters.scope)
                            assertEquals(SyncRunResult.UP_TO_DATE, SyncRunner(a, root, remote, { time }).run())
                            a.updateLocal { old -> token(2).use { old.copyOwned(entries = old.entries + it) } }
                            try { SyncRunner(a, root, lostResponse, { time }).run(); fail("Expected lost response") }
                            catch (_: IOException) { }
                            assertEquals(attempted, a.pending(a.acquire()))
                        }
                        SyncJournalStore(folder.resolve("a"), keyA).use { a ->
                            assertEquals(attempted, a.pending(a.acquire()))
                            var headRequests = 0
                            var replayed: SyncWrite? = null
                            val tracked = object : SyncRemote by remote {
                                override fun head(): SyncHead { headRequests++; return remote.head() }
                                override fun write(request: SyncWrite): SyncReceipt { replayed = request; return remote.write(request) }
                            }
                            val first = SyncRunner(a, root, tracked, { time })
                            assertEquals(SyncRunResult.UP_TO_DATE, first.run()); assertEquals(attempted, replayed)
                            assertEquals(2L, remote.head().version.revision)
                            derived.unlock(bundle).use { secondRoot ->
                                SyncJournalStore(folder.resolve("b"), keyB).use { b ->
                                    VaultDocument().use(b::initialize); b.bind(parameters.scope)
                                    val peerRemote = AccountSyncRemote(client, parameters.scope, { secondSession.accessToken })
                                    val second = SyncRunner(b, secondRoot, peerRemote, { time })
                                    assertEquals(SyncRunResult.UP_TO_DATE, second.run())
                                    b.readLocal().use { assertEquals(2, it.entries.size) }
                                    b.updateLocal { old -> token(3).use { old.copyOwned(entries = old.entries + it) } }
                                    assertEquals(SyncRunResult.UP_TO_DATE, second.run())
                                    assertEquals(SyncRunResult.UP_TO_DATE, first.run())
                                    a.readLocal().use { left -> b.readLocal().use { right ->
                                        assertEquals((1..3).map { UUID(0, it.toLong()).toString() }, left.entries.map { it.id })
                                        val l = VaultCodec.encode(left); val r = VaultCodec.encode(right)
                                        try { assertArrayEquals(l, r) } finally { l.fill(0); r.fill(0) }
                                    } }
                                    a.updateLocal { old -> token(1, "device-local-choice").use { edited -> old.copyOwned(entries = old.entries.filterNot { it.id == edited.id } + edited) } }
                                    b.updateLocal { old -> token(1, "device-remote-choice").use { edited -> old.copyOwned(entries = old.entries.filterNot { it.id == edited.id } + edited) } }
                                    assertEquals(SyncRunResult.UP_TO_DATE, second.run())
                                    assertEquals(SyncRunResult.NEEDS_RESOLUTION, first.run())
                                    val lease = a.acquire()
                                    val reviewId = a.status().reviewId!!
                                    a.readReview(lease)!!.use { r -> a.saveReview(lease, r.id, r.revision, r.conflicts.associate { it.key to MergeChoice.BOTH }) }
                                    a.readReview(lease)!!.use { r ->
                                        if (r.collisions.isNotEmpty()) a.saveReview(lease, r.id, r.revision, r.choices, r.collisions.associateWith { CollisionChoice() })
                                    }
                                    assertEquals(SyncRunResult.NEEDS_RESOLUTION, first.run())
                                    val cloudBeforeApproval = remote.head().version
                                    a.close()
                                    SyncJournalStore(folder.resolve("a"), keyA).use { reopened ->
                                        val freshLease = reopened.acquire()
                                        reopened.readReview(freshLease)!!.use { r ->
                                            assertEquals(reviewId, r.id); assertTrue(r.ready); assertFalse(r.approved)
                                            reopened.approveReview(freshLease, r.id, r.revision)
                                        }
                                        val resumed = SyncRunner(reopened, root, tracked, { time })
                                        assertEquals(SyncRunResult.UP_TO_DATE, resumed.run())
                                        assertEquals(cloudBeforeApproval.revision + 1, remote.head().version.revision)
                                        assertEquals(SyncRunResult.UP_TO_DATE, second.run())
                                        b.readLocal().use { local ->
                                            assertEquals(4, local.entries.size)
                                            assertEquals(setOf("device-local-choice", "device-remote-choice"), local.entries.mapNotNull { it.accountAlias }.toSet())
                                        }
                                        assertNull(reopened.status().reviewId)
                                        reopened.setEnabled(false)
                                        val before = headRequests
                                        assertEquals(SyncRunResult.DISABLED, resumed.run()); assertEquals(before, headRequests)
                                    }
                                }
                            }
                        }
                    }
                    client.logout(session.accessToken).execute(); client.logout(secondSession.accessToken).execute()
                }
            }
            context.getExternalFilesDir("test-evidence")!!.apply { mkdirs() }.resolve("sync-runner.json").writeText(buildJsonObject {
                put("passed", true); put("runnerOnArt", true); put("reopenedExactQueue", true)
                put("independentEncryptedFiles", 2); put("androidDevices", 1); put("offMakesNoRequest", true)
                put("persistedKeepBothReview", true); put("explicitApprovalBeforeUpload", true)
            }.toString())
        } finally {
            password.fill('\u0000'); keyA.fill(0); keyB.fill(0)
            // Only this test's freshly generated child directory, never the application vault.
            check(folder.parent == context.noBackupFilesDir.toPath() && folder.fileName.toString().startsWith("runner-test-"))
            if (java.nio.file.Files.exists(folder)) java.nio.file.Files.walk(folder).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) }
            }
        }
    }
}
