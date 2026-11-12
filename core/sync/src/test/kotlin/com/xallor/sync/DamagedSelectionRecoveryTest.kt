package com.xallor.sync

import com.xallor.crypto.Envelope
import com.xallor.model.*
import com.xallor.vault.*
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class DamagedSelectionRecoveryTest {
    @TempDir lateinit var root: Path
    private val oldKey = ByteArray(32) { 1 }
    private val key = ByteArray(32) { 2 }
    private val wrapper = ByteArray(32) { 3 }
    private val corrupt = "invalid-selector/../../outside".toByteArray() + byteArrayOf(-1, 0)
    private val prefix = "XALLOR-RETAINED-SELECTOR-1\n".toByteArray()
    private fun document(name: String) = VaultDocument(listOf(TokenEntry("Fixture", name, SecretBytes(ByteArray(20) { 9 }))))
    private fun seed(): ByteArray {
        LocalVaultRepository(root, oldKey).use { vault -> vault.initialize(); document("old").use { doc -> vault.updateLocal { doc.copyOwned() } } }
        Files.write(root.resolve("active-vault"), corrupt)
        return Files.readAllBytes(root.resolve("vault-state/state.bin"))
    }
    private fun prepare(point: VaultLocations.RecoveryPoint = VaultLocations(root).captureDamagedSelection()): VaultReplacement = document("recovered").use { doc ->
        VaultReplacement.prepare(VaultLocations(root), doc, key, recoveryPoint = point).also {
            Files.write(it.directory.resolve("key-envelope.json"), Envelope.seal(key, wrapper, "test:wrapper"))
        }
    }
    private fun verify(path: Path) {
        val bytes = Envelope.open(Files.readAllBytes(path.resolve("key-envelope.json")), wrapper, "test:wrapper")
        try { assertContentEquals(key, bytes) } finally { bytes.fill(0) }
    }

    @Test fun `explicit repair retains exact invalid selector and never opens legacy before activation`() {
        val old = seed(); val locations = VaultLocations(root)
        assertFails { locations.current() }
        val point = locations.captureDamagedSelection()
        assertEquals("RecoveryPoint([REDACTED])", point.toString())
        assertFalse(Files.exists(root.resolve("vault-generations")))
        prepare(point).use { replacement ->
            assertContentEquals(corrupt, Files.readAllBytes(root.resolve("active-vault")))
            assertFails { locations.current() }
            assertContentEquals(prefix + byteArrayOf(1) + corrupt, Files.readAllBytes(replacement.directory.resolve(VaultLocations.RETAINED_SELECTOR)))
            replacement.commit(key, ::verify)
            assertEquals(replacement.directory, locations.current().directory)
            LocalVaultRepository(replacement.directory, key).use { vault ->
                vault.initialize(); vault.readLocal().use { assertEquals("recovered", it.entries.single().accountLabel) }
            }
            assertFalse(Files.exists(replacement.directory.resolve("account.bin")))
        }
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    @Test fun `lost established pointer stays missing through cancel and records absence after success`() {
        seed(); prepare().use { it.commit(key, ::verify) }
        val original = VaultLocations(root).current().directory
        val old = Files.readAllBytes(original.resolve("vault-state/state.bin"))
        Files.delete(root.resolve("active-vault"))
        assertFails { VaultLocations(root).current() }
        prepare().use { cancelled ->
            assertContentEquals(prefix + byteArrayOf(0), Files.readAllBytes(cancelled.directory.resolve(VaultLocations.RETAINED_SELECTOR)))
        }
        assertFalse(Files.exists(root.resolve("active-vault")))
        assertFails { VaultLocations(root).current() }
        prepare().use { replacement ->
            replacement.commit(key, ::verify)
            assertEquals(replacement.directory, VaultLocations(root).current().directory)
        }
        assertContentEquals(old, Files.readAllBytes(original.resolve("vault-state/state.bin")))
    }

    @Test fun `missing selected directory requires explicit new recovery without recreating lost path`() {
        seed(); prepare().use { it.commit(key, ::verify) }
        val selected = VaultLocations(root).current().directory
        val raw = Files.readAllBytes(root.resolve("active-vault"))
        val retained = root.resolve("moved-original")
        Files.move(selected, retained)
        val old = Files.readAllBytes(retained.resolve("vault-state/state.bin"))
        assertFails { VaultLocations(root).current() }
        prepare().use { replacement ->
            assertFalse(Files.exists(selected))
            replacement.commit(key, ::verify)
            assertContentEquals(prefix + byteArrayOf(1) + raw, Files.readAllBytes(replacement.directory.resolve(VaultLocations.RETAINED_SELECTOR)))
        }
        assertFalse(Files.exists(selected)); assertContentEquals(old, Files.readAllBytes(retained.resolve("vault-state/state.bin")))
    }

    @Test fun `changed or now-valid selector rejects stale preparation and activation`() {
        seed(); val point = VaultLocations(root).captureDamagedSelection()
        Files.write(root.resolve("active-vault"), "new damage".toByteArray())
        assertFails { prepare(point).close() }
        assertFalse(Files.exists(root.resolve("vault-generations")))
        prepare().use { replacement ->
            Files.writeString(root.resolve("active-vault"), "different damage")
            assertFails { replacement.commit(key, ::verify) }
            assertFalse(replacement.committed)
        }
        prepare().use { replacement ->
            Files.writeString(root.resolve("active-vault"), "XALLOR-VAULT-ROOT-1\nlegacy\n")
            assertFails { replacement.commit(key, ::verify) }
            assertEquals(root, VaultLocations(root).current().directory)
        }
    }

    @Test fun `retained selector loss or replacement and cancelled commit keep damaged selection unchanged`() {
        val old = seed()
        prepare().use { replacement ->
            Files.delete(replacement.directory.resolve(VaultLocations.RETAINED_SELECTOR))
            assertFails { replacement.commit(key, ::verify) }
        }
        prepare().use { replacement ->
            Files.writeString(replacement.directory.resolve(VaultLocations.RETAINED_SELECTOR), "other selector")
            assertFails { replacement.commit(key, ::verify) }
        }
        prepare().use { replacement ->
            assertFails { replacement.commit(key, ::verify) { replacement.close() } }
        }
        assertContentEquals(corrupt, Files.readAllBytes(root.resolve("active-vault")))
        assertContentEquals(old, Files.readAllBytes(root.resolve("vault-state/state.bin")))
    }

    @Test fun `concurrent repairs cannot replace the first winner`() {
        seed(); val point = VaultLocations(root).captureDamagedSelection()
        prepare(point).use { first -> prepare(point).use { second ->
            first.commit(key, ::verify)
            assertFails { second.commit(key, ::verify) }
            assertEquals(first.directory, VaultLocations(root).current().directory)
            assertFalse(second.committed)
        } }
    }

    @Test fun `recovery refuses valid layouts foreign anchors oversized selectors and directory substitutions`() {
        val locations = VaultLocations(root)
        assertEquals(root, locations.current().directory)
        assertFails { locations.captureDamagedSelection() }
        seed(); val point = locations.captureDamagedSelection()
        val other = root.resolve("other"); Files.createDirectory(other); Files.write(other.resolve("active-vault"), corrupt)
        document("source").use { doc ->
            assertFails { VaultReplacement.prepare(VaultLocations(other), doc, key, recoveryPoint = point).close() }
            assertFalse(Files.exists(other.resolve("vault-generations")))
            Files.writeString(root.resolve("active-vault"), "XALLOR-VAULT-ROOT-1\nlegacy\n")
            assertFails { VaultReplacement.prepare(locations, doc, key, locations.current(), point).close() }
        }
        Files.write(root.resolve("active-vault"), ByteArray(65537))
        assertFails { locations.captureDamagedSelection() }
        Files.delete(root.resolve("active-vault")); Files.createDirectory(root.resolve("active-vault"))
        assertFails { locations.captureDamagedSelection() }
        Files.delete(root.resolve("active-vault")); Files.write(root.resolve("active-vault"), corrupt)
        Files.write(root.resolve("vault-generations"), byteArrayOf(1))
        assertFails { locations.captureDamagedSelection() }
    }
}
