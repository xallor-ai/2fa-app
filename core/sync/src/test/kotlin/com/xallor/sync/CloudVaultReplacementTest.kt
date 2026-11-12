package com.xallor.sync

import com.xallor.account.*
import com.xallor.crypto.Envelope
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.vault.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class CloudVaultReplacementTest {
    @TempDir lateinit var root: Path
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private val scope = AccountScope(id(10), id(11))
    private val head = SyncHead(scope, SyncVersion(id(12), 2, 4), true)
    private val key = ByteArray(32) { 2 }
    private val oldKey = ByteArray(32) { 1 }
    private val wrapperKey = ByteArray(32) { 3 }
    private val context = "xallor:account-local:v1"
    private fun source() = SyncDocument(VaultDocument(listOf(TokenEntry("GitHub", "original-name",
        SecretBytes(ByteArray(20) { 9 }), OtpParameters(OtpAlgorithm.SHA512, 8, 45), id(1), "alias", id(2), "github")),
        listOf(TokenGroup(id(2), "Work")), deletions = listOf(TokenDeletion(id(4), id(5), 123))), setOf(id(3)))

    private fun withAccount(block: (AccountLocalState) -> Unit) {
        AccountKeys.enroll(scope, "public test recovery password".toCharArray()).use { enrolled ->
            val token = WireBytes.encode(ByteArray(32) { 7 })
            AccountLocalState("https://api.example.test/", SessionReply(token, token, 123, 456,
                AccountInfo(scope, "recovery@example.test", "Recovered", 1)), enrolled.bundle).use { identity ->
                identity.copyOwned(root = enrolled.vaultKey, recovery = enrolled.recoveryKey).use(block)
            }
        }
    }
    private fun seed(): ByteArray {
        LocalVaultRepository(root, oldKey).use { vault ->
            vault.initialize(); source().use { doc -> vault.updateLocal { doc.vault.copyOwned() } }
        }
        Files.write(root.resolve("account.bin"), byteArrayOf(11, 22))
        return Files.readAllBytes(root.resolve("vault-state/state.bin"))
    }
    private fun prepare(account: AccountLocalState): VaultReplacement = source().use { doc ->
        VaultReplacement.prepareCloud(VaultLocations(root), doc, head, account, key).also {
            // Public desktop wrapper fixture, not Android Keystore verification.
            Files.write(it.directory.resolve("key-envelope.json"), Envelope.seal(key, wrapperKey, "test:wrapper"))
        }
    }
    private fun verify(path: Path) {
        val actual = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), wrapperKey, "test:wrapper")
        try { assertContentEquals(key, actual) } finally { actual.fill(0) }
    }
    private fun assertOld(bytes: ByteArray) {
        assertEquals(root, VaultLocations(root).current().directory)
        assertContentEquals(bytes, Files.readAllBytes(root.resolve("vault-state/state.bin")))
        assertContentEquals(byteArrayOf(11, 22), Files.readAllBytes(root.resolve("account.bin")))
    }
    private fun assertSame(expected: ByteArray, actual: ByteArray) {
        try { assertContentEquals(expected, actual) } finally { expected.fill(0); actual.fill(0) }
    }

    @Test fun `cloud commit reopens full baseline account root and recovery under new device key`() = withAccount { account ->
        val old = seed()
        prepare(account).use { replacement ->
            assertOld(old)
            replacement.commit(key, ::verify)
            assertEquals(replacement.directory, VaultLocations(root).current().directory)
            LocalVaultRepository(replacement.directory, key).use { vault ->
                vault.initialize()
                val status = vault.journal.status()
                assertTrue(status.caughtUp); assertNull(status.pendingOperation); assertEquals(head.version, status.baseline)
                vault.journal.readBase(vault.journal.acquire()).use { base -> source().use { expected ->
                    assertSame(SyncDocumentCodec.encode(expected), SyncDocumentCodec.encode(base))
                } }
            }
            EncryptedFileStore(replacement.directory.resolve("account.bin"), key, context).use { store -> store.inspect { raw ->
                AccountLocalCodec.decode(raw!!).use { decoded -> assertSame(AccountLocalCodec.encode(account), AccountLocalCodec.encode(decoded)) }
            } }
            EncryptedFileStore(replacement.directory.resolve("account.bin"), oldKey, context).use { store -> assertFails { store.read() } }
        }
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
        assertContentEquals(byteArrayOf(11, 22), Files.readAllBytes(root.resolve("account.bin")))
    }

    @Test fun `disabled sync keeps complete baseline and stays disabled after reopen`() = withAccount { account ->
        account.copyOwned(syncEnabled = false).use { disabled -> prepare(disabled).use { replacement ->
            replacement.commit(key, ::verify)
            LocalVaultRepository(replacement.directory, key).use { vault ->
                vault.initialize(); assertFalse(vault.journal.status().enabled)
                vault.journal.inspectRestoredBaseline(head, false) { assertEquals(setOf(id(3)), it.deletedGroups) }
                vault.journal.setEnabled(true)
                assertTrue(vault.journal.status().caughtUp)
            }
            EncryptedFileStore(replacement.directory.resolve("account.bin"), key, context).use { store -> store.inspect { raw ->
                AccountLocalCodec.decode(raw!!).use { assertFalse(it.syncEnabled) }
            } }
        } }
    }

    @Test fun `invalid account head and empty cloud reject before allocating a directory`() = withAccount { account ->
        val old = seed()
        source().use { doc ->
            for (invalid in listOf(head.copy(enabled = false), head.copy(enabled = false, requiresConfirmation = true),
                head.copy(version = head.version.copy(revision = 0)), head.copy(scope = AccountScope(id(20), id(21))))) {
                assertFails { VaultReplacement.prepareCloud(VaultLocations(root), doc, invalid, account, key).close() }
            }
            AccountLocalState().use { empty -> assertFails { VaultReplacement.prepareCloud(VaultLocations(root), doc, head, empty, key).close() } }
            AccountLocalState(account.origin, account.session, account.bundle).use { locked ->
                assertFails { VaultReplacement.prepareCloud(VaultLocations(root), doc, head, locked, key).close() }
            }
            assertFails { VaultReplacement.prepareCloud(VaultLocations(root), doc, head, account, ByteArray(31)).close() }
        }
        SyncDocument(VaultDocument()).use { empty -> assertFails { VaultReplacement.prepareCloud(VaultLocations(root), empty, head, account, key).close() } }
        assertFalse(Files.exists(root.resolve("vault-generations"))); assertOld(old)
    }

    @Test fun `missing corrupt and valid but changed encrypted accounts cannot activate`() = withAccount { account ->
        val old = seed()
        val mutations: List<(Path) -> Unit> = listOf(
            { Files.delete(it.resolve("account.bin")) },
            { Files.write(it.resolve("account.bin"), byteArrayOf(0, 1)) },
            { path -> EncryptedFileStore(path.resolve("account.bin"), key, context).use { store ->
                account.copyOwned(syncEnabled = false).use { changed -> store.update { AccountLocalCodec.encode(changed) } }
            } },
            { path -> EncryptedFileStore(path.resolve("account.bin"), key, context).use { store ->
                AccountLocalState().use { loggedOut -> store.update { AccountLocalCodec.encode(loggedOut) } }
            } },
        )
        for (mutate in mutations) prepare(account).use { replacement ->
            mutate(replacement.directory); assertFails { replacement.commit(key, ::verify) }; assertFalse(replacement.committed); assertOld(old)
        }
    }

    @Test fun `baseline history binding and ciphertext changes are detected even with same local tokens`() = withAccount { account ->
        val old = seed()
        val mutations: List<(SyncJournalStore) -> Unit> = listOf(
            { it.unbind() }, { it.setEnabled(false) },
            { it.observe(it.acquire(), head.copy(version = head.version.copy(revision = 5))) },
            { it.holdReset(head.copy(enabled = false, requiresConfirmation = true)) },
            { journal ->
                // Valid encrypted replacement baseline, identical token data, altered group deletion history.
                source().use { doc -> SyncDocument(doc.vault.copyOwned(), setOf(id(3), id(30))).use { changed ->
                    journal.acceptDownload(journal.acquire(), journal.status().localRevision, head, changed, VaultTime(0, 0, "test"))
                } }
            },
        )
        for (mutate in mutations) prepare(account).use { replacement ->
            LocalVaultRepository(replacement.directory, key).use { vault -> vault.initialize(); mutate(vault.journal) }
            assertFails { replacement.commit(key, ::verify) }; assertOld(old)
        }
        prepare(account).use { replacement ->
            // Corrupt only the referenced baseline blob; keep local data and manifest valid.
            EncryptedFileStore(replacement.directory.resolve("vault-state/state.bin"), key, "xallor:sync-journal:v1").use { store -> store.inspect { raw ->
                val ref = JournalCodec.decode(raw!!).binding!!.baseline!!.document
                Files.write(replacement.directory.resolve("vault-state/objects/${ref.id}.bin"), ByteArray(80))
            } }
            assertFails { replacement.commit(key, ::verify) }; assertOld(old)
        }
    }

    @Test fun `cancelled failed and stale cloud commits retain old selection and credentials`() = withAccount { account ->
        val old = seed()
        prepare(account).use { replacement ->
            assertFails { replacement.commit(key, ::verify) { error("Injected activation failure") } }; assertOld(old)
        }
        val cancelled = prepare(account); cancelled.close()
        assertFails { cancelled.commit(key, ::verify) }; assertOld(old)
        prepare(account).use { first -> prepare(account).use { stale ->
            first.commit(key, ::verify)
            assertFails { stale.commit(key, ::verify) }
            assertEquals(first.directory, VaultLocations(root).current().directory)
        } }
    }

    @Test fun `close while cloud commit awaits activation rejects late completion`() = withAccount { account ->
        val old = seed()
        val ready = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val replacement = prepare(account)
        try {
            val result = executor.submit<Boolean> { runCatching {
                replacement.commit(key, ::verify) { ready.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
            }.isFailure }
            assertTrue(ready.await(10, TimeUnit.SECONDS)); replacement.close(); release.countDown()
            assertTrue(result.get(10, TimeUnit.SECONDS)); assertOld(old)
        } finally { replacement.close(); release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)) }
    }
}
