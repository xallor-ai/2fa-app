package com.xallor.sync

import com.xallor.backup.BackupService
import com.xallor.crypto.Envelope
import com.xallor.model.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class VaultReplacementTest {
    @TempDir lateinit var root: Path
    private val oldKey = ByteArray(32) { 1 }
    private val newKey = ByteArray(32) { 2 }
    // This envelope exercises real crypto; it is NOT an Android Keystore substitute claim.
    private val wrapperKey = ByteArray(32) { 3 }
    private fun fixture(name: String = "recovered"): VaultDocument {
        val group = TokenGroup(UUID(0, 2).toString(), "Work")
        return VaultDocument(listOf(TokenEntry("GitHub", name, SecretBytes(ByteArray(20) { 9 }),
            OtpParameters(OtpAlgorithm.SHA256, 8, 60), UUID(0, 1).toString(), "alias", group.id, "github")), listOf(group))
    }
    private fun seed(): ByteArray {
        LocalVaultRepository(root, oldKey).use { vault ->
            vault.initialize(); fixture("original").use { doc -> vault.updateLocal { doc.copyOwned() } }
        }
        Files.write(root.resolve("key-envelope.json"), Envelope.seal(oldKey, wrapperKey, "fixture:wrapper"))
        Files.write(root.resolve("account.bin"), Envelope.seal(byteArrayOf(1, 2, 3), oldKey, "fixture:account"))
        return Files.readAllBytes(root.resolve("vault-state/state.bin"))
    }
    private fun prepare(locations: VaultLocations = VaultLocations(root)): VaultReplacement = fixture().use { doc ->
        VaultReplacement.prepare(locations, doc, newKey).also {
            Files.write(it.directory.resolve("key-envelope.json"), Envelope.seal(newKey, wrapperKey, "fixture:wrapper"))
        }
    }
    private fun verifyWrapper(path: Path) {
        val key = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), wrapperKey, "fixture:wrapper")
        try { assertContentEquals(newKey, key) } finally { key.fill(0) }
    }

    @Test fun `verified independent backup selects new encrypted vault and retains old credentials`() {
        val old = seed()
        val oldWrapper = Files.readAllBytes(root.resolve("key-envelope.json"))
        val oldAccount = Files.readAllBytes(root.resolve("account.bin"))
        val password = "independent-backup-password".toCharArray()
        val backup = fixture().use { BackupService.export(it, password) }
        try { BackupService.decrypt(backup, password).use { verified ->
            VaultReplacement.prepare(VaultLocations(root), verified, newKey).use { replacement ->
                Files.write(replacement.directory.resolve("key-envelope.json"), Envelope.seal(newKey, wrapperKey, "fixture:wrapper"))
                assertEquals(root, VaultLocations(root).current().directory)
                replacement.commit(newKey, ::verifyWrapper)
                assertTrue(replacement.committed)
                assertEquals(replacement.directory, VaultLocations(root).current().directory)
                assertFalse(Files.exists(replacement.directory.resolve("account.bin")))
                LocalVaultRepository(replacement.directory, newKey).use { vault ->
                    vault.initialize(); vault.readLocal().use { assertContentEquals(VaultCodec.encode(verified), VaultCodec.encode(it)) }
                }
                LocalVaultRepository(replacement.directory, oldKey).use { vault -> assertFails { vault.initialize() } }
            }
        } } finally { backup.fill(0); password.fill('\u0000') }
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
        assertContentEquals(oldWrapper, Files.readAllBytes(root.resolve("key-envelope.json")))
        assertContentEquals(oldAccount, Files.readAllBytes(root.resolve("account.bin")))
    }

    @Test fun `wrong backup password never reaches replacement or changes old root`() {
        val old = seed()
        val backup = fixture().use { BackupService.export(it, "independent-backup-password".toCharArray()) }
        try { assertFails {
            BackupService.decrypt(backup, "wrong".toCharArray()).use { VaultReplacement.prepare(VaultLocations(root), it, newKey).close() }
        } } finally { backup.fill(0) }
        assertEquals(root, VaultLocations(root).current().directory)
        assertFalse(Files.exists(root.resolve("vault-generations")))
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    @Test fun `cancel or failure before pointer commit preserves old selection`() {
        val old = seed()
        prepare().use { replacement ->
            assertFailsWith<IOException> { replacement.commit(newKey, ::verifyWrapper) { throw IOException("injected before pointer replacement") } }
            assertFalse(replacement.committed)
            assertEquals(root, VaultLocations(root).current().directory)
        }
        val cancelled = prepare(); cancelled.close()
        assertFails { cancelled.commit(newKey, ::verifyWrapper) }
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    @Test fun `late completion after close cannot activate replacement`() {
        seed()
        val ready = CountDownLatch(1); val release = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        val replacement = prepare()
        try {
            val future = pool.submit<Boolean> {
                runCatching { replacement.commit(newKey, ::verifyWrapper) { ready.countDown(); check(release.await(10, TimeUnit.SECONDS)) } }.isFailure
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            replacement.close(); release.countDown()
            assertTrue(future.get(10, TimeUnit.SECONDS))
            assertEquals(root, VaultLocations(root).current().directory)
            assertFalse(replacement.committed)
        } finally { release.countDown(); replacement.close(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS)) }
    }

    @Test fun `stale second replacement cannot overwrite committed selection`() {
        seed()
        prepare(VaultLocations(root)).use { first -> prepare(VaultLocations(root)).use { second ->
            first.commit(newKey, ::verifyWrapper)
            assertFails { second.commit(newKey, ::verifyWrapper) }
            assertEquals(first.directory, VaultLocations(root).current().directory)
            assertTrue(Files.exists(second.directory.resolve("vault-state/state.bin")))
            assertFails { first.commit(newKey, ::verifyWrapper) }
        } }
    }

    @Test fun `stale host selection cannot start recovery after another host switched`() {
        seed()
        val locations = VaultLocations(root)
        val captured = locations.current()
        prepare(locations).use { first ->
            first.commit(newKey, ::verifyWrapper)
            fixture().use { source -> assertFails {
                VaultReplacement.prepare(locations, source, newKey, captured).close()
            } }
            assertEquals(first.directory, locations.current().directory)
            Files.list(root.resolve("vault-generations")).use { assertEquals(1L, it.count()) }
        }
    }

    @Test fun `missing wrapper wrong wrapper and changed staged content are rejected`() {
        val old = seed()
        prepare().use { replacement ->
            Files.delete(replacement.directory.resolve("key-envelope.json"))
            assertFails { replacement.commit(newKey, ::verifyWrapper) }
        }
        prepare().use { replacement ->
            Files.write(replacement.directory.resolve("key-envelope.json"), Envelope.seal(oldKey, wrapperKey, "fixture:wrapper"))
            assertFails { replacement.commit(newKey, ::verifyWrapper) }
        }
        prepare().use { replacement ->
            LocalVaultRepository(replacement.directory, newKey).use { vault ->
                vault.initialize(); fixture("unexpected").use { changed -> vault.updateLocal { changed.copyOwned() } }
            }
            assertFails { replacement.commit(newKey, ::verifyWrapper) }
        }
        prepare().use { replacement ->
            Files.write(replacement.directory.resolve("vault-state/state.bin"), byteArrayOf(0, 1))
            assertFails { replacement.commit(newKey, ::verifyWrapper) }
        }
        assertEquals(root, VaultLocations(root).current().directory)
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    @Test fun `lost or malformed pointer never falls back to retained legacy`() {
        seed()
        prepare().use { it.commit(newKey, ::verifyWrapper) }
        Files.delete(root.resolve("active-vault"))
        assertFails { VaultLocations(root).current() }
        for (bad in listOf("", "XALLOR-VAULT-ROOT-1\n../outside\n", "XALLOR-VAULT-ROOT-2\nlegacy\n", "x".repeat(81))) {
            Files.writeString(root.resolve("active-vault"), bad)
            assertFails { VaultLocations(root).current() }
        }
    }

    @Test fun `missing selected directory is not silently recreated`() {
        seed()
        prepare().use { replacement ->
            replacement.commit(newKey, ::verifyWrapper)
            Files.move(replacement.directory, root.resolve("retained-for-test"))
            assertFails { VaultLocations(root).current() }
            assertFalse(Files.exists(replacement.directory))
        }
    }

    @Test fun `new JVM reads committed selection and ciphertext`() {
        seed()
        prepare().use { it.commit(newKey, ::verifyWrapper) }
        assertEquals(0, runProcess("read"))
    }

    @Test fun `abrupt process termination before and after switch selects complete old or new vault`() {
        val old = seed()
        assertEquals(71, runProcess("stage-and-halt"))
        assertEquals(root, VaultLocations(root).current().directory)
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
        assertEquals(72, runProcess("commit-and-halt"))
        assertNotEquals(root, VaultLocations(root).current().directory)
        assertEquals(0, runProcess("read"))
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    private fun runProcess(mode: String): Int {
        val java = Path.of(System.getProperty("java.home"), "bin", if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
        val process = ProcessBuilder(java.toString(), "-Xmx128m", "-cp", System.getProperty("xallor.sync.testClasspath"),
            "com.xallor.sync.ReplacementProcessProbe", root.toString(), mode).redirectErrorStream(true).start()
        return try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS))
            val code = process.exitValue()
            assertTrue(code in listOf(0, 71, 72), process.inputStream.bufferedReader().readText())
            code
        } finally { if (process.isAlive) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS) }
    }
}

/** Separate JVM, public fixed fixture key only; no Android or Keystore claim. */
object ReplacementProcessProbe {
    @JvmStatic fun main(args: Array<String>) {
        val root = Path.of(args[0])
        if (args[1] != "read") {
            val key = ByteArray(32) { 2 }
            VaultDocument(listOf(TokenEntry("GitHub", "recovered", SecretBytes(ByteArray(20) { 9 })))).use { doc ->
                val replacement = VaultReplacement.prepare(VaultLocations(root), doc, key)
                Files.write(replacement.directory.resolve("key-envelope.json"), Envelope.seal(key, ByteArray(32) { 3 }, "fixture:wrapper"))
                if (args[1] == "stage-and-halt") Runtime.getRuntime().halt(71)
                replacement.commit(key, { path ->
                    val decoded = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), ByteArray(32) { 3 }, "fixture:wrapper")
                    try { check(decoded.contentEquals(key)) } finally { decoded.fill(0) }
                })
                Runtime.getRuntime().halt(72)
            }
        }
        val selected = VaultLocations(root).current().directory
        check(selected != root)
        LocalVaultRepository(selected, ByteArray(32) { 2 }).use { vault ->
            vault.initialize(); vault.readLocal().use { check(it.entries.single().accountLabel == "recovered") }
        }
    }
}
