package com.xallor.app

import com.xallor.app.backup.BackupRecoveryCoordinator
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.vault.VaultDocument
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BackupRecoveryCoordinatorTest {
    @Test fun `new selection and cancellation reject stale input and clear owned buffers`() {
        BackupRecoveryCoordinator().use { coordinator ->
            val first = coordinator.generation
            val original = byteArrayOf(1, 2, 3)
            assertTrue(coordinator.acceptFile(first, original))
            val worker = requireNotNull(coordinator.copyEncrypted())
            coordinator.cancelRestore()
            assertTrue(original.all { it == 0.toByte() })
            assertArrayEquals(byteArrayOf(1, 2, 3), worker)
            worker.fill(0)
            val late = byteArrayOf(4, 5, 6)
            assertFalse(coordinator.acceptFile(first, late))
            assertTrue(late.all { it == 0.toByte() })
            assertNull(coordinator.copyEncrypted())
        }
    }

    @Test fun `late decrypted previews are closed while published copies have independent ownership`() {
        BackupRecoveryCoordinator().use { coordinator ->
            val old = coordinator.generation
            val secret = SecretBytes(ByteArray(20) { 7 })
            val late = VaultDocument(listOf(TokenEntry("GitHub", "public-user", secret)))
            coordinator.cancelRestore()
            assertFalse(coordinator.acceptPreview(old, late))
            assertThrows(IllegalStateException::class.java) { secret.useBytes { it.size } }
            val published = VaultDocument(listOf(TokenEntry("GitHub", "public-user", SecretBytes(ByteArray(20) { 9 }))))
            assertTrue(coordinator.acceptPreview(coordinator.generation, published))
            requireNotNull(coordinator.copyPreview()).use { owned ->
                coordinator.cancelRestore()
                owned.entries.single().secret.useBytes { assertEquals(9.toByte(), it.first()) }
                assertThrows(IllegalStateException::class.java) { published.entries.single().secret.useBytes { it.size } }
            }
        }
    }

    @Test fun `export material transfers once and closes unconsumed bytes`() {
        val coordinator = BackupRecoveryCoordinator()
        val replaced = byteArrayOf(1)
        val exported = byteArrayOf(2)
        coordinator.stageExport(replaced)
        coordinator.stageExport(exported)
        assertEquals(0.toByte(), replaced.single())
        assertSame(exported, coordinator.takeExport())
        assertNull(coordinator.takeExport())
        coordinator.close()
        assertEquals(2.toByte(), exported.single())
        exported.fill(0)
        val abandoned = byteArrayOf(3)
        coordinator.stageExport(abandoned)
        coordinator.close()
        assertEquals(0.toByte(), abandoned.single())
    }
}
