package com.xallor.sync

import com.xallor.model.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class LocalVaultRepositoryTest {
    @TempDir lateinit var root: Path
    private val key = ByteArray(32) { 8 }
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun fixture(): VaultDocument = VaultDocument(listOf(TokenEntry("GitHub", "original", SecretBytes(ByteArray(20) { 9 }),
        OtpParameters(OtpAlgorithm.SHA256, 8, 60), id(1), "alias", id(2), "github")), listOf(TokenGroup(id(2), "Work")))
    private fun seed(document: VaultDocument) = EncryptedFileStore(root.resolve("vault.bin"), key, "xallor:local:v1").use { it.update { VaultCodec.encode(document) } }

    @Test fun `legacy migration preserves complete document including undo and future reads use only the journal`() {
        fixture().use { source -> DeletionHistory.delete(source, id(1), VaultTime(100, 100, "boot")).use { deleted ->
            seed(deleted)
            val expected = VaultCodec.encode(deleted)
            LocalVaultRepository(root, key).use { repository ->
                assertFailsWith<IllegalStateException> { repository.readLocal() }
                repository.initialize(); repository.initialize()
                repository.readLocal().use { assertContentEquals(expected, VaultCodec.encode(it)) }
                val snapshot=repository.readLocalWithRevision()
                snapshot.second.use { assertEquals(0L,snapshot.first); assertContentEquals(expected,VaultCodec.encode(it)) }
                assertFalse(Files.exists(root.resolve("vault.bin")))
                assertTrue(Files.exists(root.resolve("vault-state/ready.bin")))
                repository.updateLocal { DeletionHistory.undo(it, deleted.pendingUndo!!.operationId, VaultTime(100, 101, "boot")) }
            }
            // A stray old-format file must never take precedence over an established journal.
            VaultDocument().use(::seed)
            LocalVaultRepository(root, key).use { repository ->
                repository.initialize()
                repository.readLocal().use { assertContentEquals(VaultCodec.encode(source), VaultCodec.encode(it)) }
                assertFalse(Files.exists(root.resolve("vault.bin")))
            }
        } }
    }

    @Test fun `failed manifest or readiness commits preserve legacy and resume without importing it twice`() {
        fixture().use(::seed)
        val original = Files.readAllBytes(root.resolve("vault.bin"))
        LocalVaultRepository(root, key, beforeMigrationCommit = { throw IOException("before commit") }).use { repository ->
            assertFailsWith<IOException> { repository.initialize() }
            assertFailsWith<IllegalStateException> { repository.journal }
            assertContentEquals(original, Files.readAllBytes(root.resolve("vault.bin")))
        }
        LocalVaultRepository(root, key, beforeReadyCommit = { throw IOException("before ready") }).use { repository ->
            assertFailsWith<IOException> { repository.initialize() }
            assertTrue(Files.exists(root.resolve("vault-state/state.bin")))
            assertContentEquals(original, Files.readAllBytes(root.resolve("vault.bin")))
        }
        // Existing committed journal wins even if the obsolete source changes before migration resumes.
        VaultDocument().use(::seed)
        LocalVaultRepository(root, key).use { repository ->
            repository.initialize()
            repository.readLocal().use { assertEquals("alias", it.entries.single().displayAccount) }
        }
    }

    @Test fun `corrupt old data and missing completed journal never become an empty replacement`() {
        fixture().use(::seed)
        val file = root.resolve("vault.bin")
        val corrupt = Files.readAllBytes(file).also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        Files.write(file, corrupt)
        LocalVaultRepository(root, key).use { repository ->
            assertFails { repository.initialize() }
            assertContentEquals(corrupt, Files.readAllBytes(file))
            assertFalse(Files.exists(root.resolve("vault-state/ready.bin")))
        }
        Files.delete(file) // Replace only the deliberate corrupt fixture, after preservation was asserted.
        fixture().use(::seed)
        LocalVaultRepository(root, key).use { it.initialize() }
        Files.delete(root.resolve("vault-state/state.bin"))
        VaultDocument().use(::seed)
        LocalVaultRepository(root, key).use { repository ->
            assertFailsWith<JournalFormatException> { repository.initialize() }
            assertTrue(Files.exists(file))
            assertFalse(Files.exists(root.resolve("vault-state/state.bin")))
        }
    }

    @Test fun `missing journal and readiness with existing objects never reinitialize or collect old data`() {
        for (staleLegacy in listOf(false, true)) {
            val home = root.resolve(if (staleLegacy) "stale-legacy" else "no-legacy")
            LocalVaultRepository(home, key).use { repository ->
                repository.initialize()
                fixture().use { source -> repository.updateLocal { source.copyOwned() } }
            }
            if (staleLegacy) EncryptedFileStore(home.resolve("vault.bin"), key, "xallor:local:v1").use { store ->
                VaultDocument().use { stale -> store.update { VaultCodec.encode(stale) } }
            }
            Files.delete(home.resolve("vault-state/state.bin"))
            Files.delete(home.resolve("vault-state/ready.bin"))
            val original = Files.walk(home).use { files -> files.filter { Files.isRegularFile(it) && !it.toString().endsWith(".lock") }
                .toList().associateWith(Files::readAllBytes) }
            assertTrue(original.keys.any { it.parent.fileName.toString() == "objects" })
            repeat(2) {
                LocalVaultRepository(home, key).use { repository ->
                    assertFailsWith<JournalFormatException> { repository.initialize() }
                    assertFailsWith<IllegalStateException> { repository.readLocal() }
                    assertFailsWith<IllegalStateException> { repository.updateLocal { VaultDocument() } }
                }
                assertFalse(Files.exists(home.resolve("vault-state/state.bin")))
                assertFalse(Files.exists(home.resolve("vault-state/ready.bin")))
                original.forEach { (file, bytes) -> assertContentEquals(bytes, Files.readAllBytes(file)) }
            }
        }
    }

    @Test fun `new installations initialize an encrypted empty vault and closed sessions cannot reopen it`() {
        val repository = LocalVaultRepository(root, key)
        repository.initialize()
        repository.readLocal().use { assertTrue(it.entries.isEmpty()) }
        assertEquals("LocalVaultRepository([REDACTED])", repository.toString())
        repository.close()
        assertFailsWith<IllegalStateException> { repository.initialize() }
        assertFailsWith<IllegalStateException> { repository.readLocal() }
    }
}
