package com.xallor.app

import com.xallor.app.importing.ImportCoordinator
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.vault.VaultDocument
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.Base64

class ImportCoordinatorTest {
    private val uri = "otpauth://totp/GitHub:public-user?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"

    private fun page(index: Int, batch: Int = 42, type: Int = 2): String {
        fun number(field: Int, value: Int) = byteArrayOf((field * 8).toByte(), value.toByte())
        fun bytes(field: Int, value: ByteArray) = byteArrayOf((field * 8 + 2).toByte(), value.size.toByte()) + value
        val token = bytes(1, "12345678901234567890".toByteArray()) + bytes(2, "GitHub:user-$index".toByteArray()) +
            bytes(3, "GitHub".toByteArray()) + number(4, 1) + number(5, 1) + number(6, type)
        val payload = bytes(1, token) + number(2, 1) + number(3, 2) + number(4, index) + number(5, batch)
        return "otpauth-migration://offline?data=" + Base64.getEncoder().encodeToString(payload)
    }

    @Test fun `Google batches preserve progress skips and source policy without accepting a foreign page`() {
        ImportCoordinator().use { coordinator ->
            val initial = coordinator.begin(true)
            val partial = requireNotNull(coordinator.accept(page(1), initial.generation, emptyList()))
            assertEquals(1, partial.received)
            assertEquals(2, partial.expected)
            assertNull(partial.rows)
            assertThrows(IllegalStateException::class.java) { coordinator.prepare(setOf("unknown")) }
            assertEquals(1, coordinator.accept(page(1), initial.generation, emptyList())!!.received)
            assertThrows(IllegalArgumentException::class.java) { coordinator.accept(page(0, batch = 43), initial.generation, emptyList()) }
            val complete = requireNotNull(coordinator.accept(page(0, type = 1), initial.generation, emptyList()))
            assertEquals(2, complete.received)
            assertEquals(1, complete.skipped.values.sum())
            coordinator.prepare(setOf(complete.rows!!.single().id)).use { prepared ->
                assertTrue(prepared.google)
                assertNull(prepared.issuerPrefix)
                coordinator.cancel()
                VaultDocument().use { current -> prepared.merge(current).use { assertEquals(1, it.added) } }
            }
        }
    }

    @Test fun `standard scan preserves explicit issuer provenance while Google batch duplicates cannot be selected`() {
        ImportCoordinator().use { coordinator ->
            var initial = coordinator.begin(false)
            val standard = requireNotNull(coordinator.accept(uri, initial.generation, emptyList()))
            coordinator.prepare(setOf(standard.rows!!.single().id)).use {
                assertFalse(it.google)
                assertEquals("GitHub", it.issuerPrefix)
            }
            initial = coordinator.begin(true)
            coordinator.accept(page(1), initial.generation, emptyList())
            val complete = coordinator.accept(page(0), initial.generation, emptyList())!!
            assertEquals(listOf(false, true), complete.rows!!.map { it.duplicate })
            assertThrows(IllegalArgumentException::class.java) { coordinator.prepare(setOf(complete.rows.last().id)) }
        }
    }

    @Test fun `old scanner callbacks cannot populate a new import session`() {
        ImportCoordinator().use { coordinator ->
            val old = coordinator.begin(false)
            val fresh = coordinator.begin(false)
            assertNull(coordinator.accept(uri, old.generation, emptyList()))
            val preview = requireNotNull(coordinator.accept(uri, fresh.generation, emptyList()))
            assertEquals(1, preview.received)
            assertEquals(1, preview.rows!!.size)
            coordinator.cancel()
            assertNull(coordinator.accept(uri, fresh.generation, emptyList()))
        }
    }

    @Test fun `prepared import owns data after cancellation and commit rechecks duplicate credentials`() {
        ImportCoordinator().use { coordinator ->
            val initial = coordinator.begin(false)
            val preview = requireNotNull(coordinator.accept(uri, initial.generation, emptyList()))
            val selected = setOf(preview.rows!!.single().id)
            coordinator.prepare(selected).use { prepared ->
                coordinator.cancel()
                VaultDocument().use { current -> prepared.merge(current).use { result ->
                    assertEquals(1, result.added)
                    assertEquals("public-user", result.document.entries.single().accountLabel)
                } }
                TokenEntry("Renamed", "different-label", SecretBytes(byteArrayOf(72,101,108,108,111,33,222.toByte(),173.toByte(),190.toByte(),239.toByte()))).use { duplicate ->
                    VaultDocument(listOf(duplicate)).use { current -> prepared.merge(current).use { result ->
                        assertEquals(0, result.added)
                        assertEquals(1, result.duplicates)
                    } }
                }
                prepared.close()
                VaultDocument().use { current -> assertThrows(IllegalStateException::class.java) { prepared.merge(current) } }
            }
        }
    }

    @Test fun `empty unknown and duplicate selections are rejected before allocating a commit`() {
        ImportCoordinator().use { coordinator ->
            val initial = coordinator.begin(false)
            val preview = requireNotNull(coordinator.accept(uri, initial.generation, emptyList()))
            assertThrows(IllegalArgumentException::class.java) { coordinator.prepare(emptySet()) }
            assertThrows(IllegalArgumentException::class.java) { coordinator.prepare(setOf("unknown")) }
            coordinator.prepare(setOf(preview.rows!!.single().id)).use { prepared ->
                VaultDocument().use { current -> prepared.merge(current).use { result ->
                    val fresh = coordinator.begin(false)
                    val repeated = requireNotNull(coordinator.accept(uri, fresh.generation, result.document.entries))
                    assertTrue(repeated.rows!!.single().duplicate)
                    assertThrows(IllegalArgumentException::class.java) { coordinator.prepare(setOf(repeated.rows.single().id)) }
                } }
            }
        }
    }
}
