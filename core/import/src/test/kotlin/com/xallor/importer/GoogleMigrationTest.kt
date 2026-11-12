package com.xallor.importer

import com.xallor.model.OtpAlgorithm
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.util.Base64
import kotlin.test.*

class GoogleMigrationTest {
    // Fixture writer is test-only; production has no matching protobuf encoder.
    private fun varint(value: Long): ByteArray {
        var n = value
        val bytes = mutableListOf<Byte>()
        do {
            var byte = (n and 127).toInt()
            n = n ushr 7
            if (n != 0L) byte = byte or 128
            bytes.add(byte.toByte())
        } while (n != 0L)
        return bytes.toByteArray()
    }
    private fun int(field: Int, value: Long) = varint((field shl 3).toLong()) + varint(value)
    private fun blob(field: Int, bytes: ByteArray) = varint(((field shl 3) or 2).toLong()) + varint(bytes.size.toLong()) + bytes
    private fun item(name: String = "GitHub:alex", type: Long = 2, algorithm: Long = 1, digits: Long = 1) =
        blob(1, "12345678901234567890".toByteArray()) + blob(2, name.toByteArray()) + blob(3, "GitHub".toByteArray()) +
            int(4, algorithm) + int(5, digits) + int(6, type)
    private fun payload(total: Long = 1, index: Long = 0, id: Long = 42, version: Long = 1, items: List<ByteArray> = listOf(item())) =
        items.fold(byteArrayOf()) { acc, entry -> acc + blob(1, entry) } + int(2, version) + int(3, total) + int(4, index) + int(5, id)
    private fun uri(bytes: ByteArray) = "otpauth-migration://offline?data=" + Base64.getEncoder().encodeToString(bytes)
    private fun page(total: Long = 1, index: Long = 0, id: Long = 42, name: String = "GitHub:alex") =
        GoogleMigration.parse(uri(payload(total, index, id, items = listOf(item(name)))))

    @Test fun `supported entry maps parameters and strips matching issuer prefix`() {
        GoogleMigration.parse(uri(payload(items = listOf(item(algorithm = 3, digits = 2))))).use {
            assertEquals(1, it.items.size)
            assertEquals("alex", it.items[0].token!!.accountLabel)
            assertEquals(OtpAlgorithm.SHA512, it.items[0].token!!.parameters.algorithm)
            assertEquals(8, it.items[0].token!!.parameters.digits)
            assertEquals(30, it.items[0].token!!.parameters.periodSeconds)
        }
    }

    @Test fun `unsupported entries report categories without discarding supported entries`() {
        GoogleMigration.parse(uri(payload(items = listOf(item(), item(type = 1), item(algorithm = 4), item(digits = 0), item(name = ""))))).use {
            assertNotNull(it.items[0].token)
            assertEquals(listOf(null, MigrationSkip.UNSUPPORTED_TYPE, MigrationSkip.UNSUPPORTED_ALGORITHM,
                MigrationSkip.UNSUPPORTED_DIGITS, MigrationSkip.INVALID_ENTRY), it.items.map { item -> item.skipped })
        }
    }

    @Test fun `out of order pages and exact duplicates produce one ordered batch`() {
        MigrationBatch().use { batch ->
            batch.add(page(2, 1, name = "second"))
            assertFalse(batch.isComplete)
            assertFailsWith<IllegalStateException> { batch.takeComplete() }
            val duplicate = page(2, 1, name = "second")
            batch.add(duplicate)
            assertFailsWith<IllegalStateException> { duplicate.items[0].token!!.secret.useBytes { it.size } }
            assertEquals(1, batch.received)
            batch.add(page(2, 0, name = "first"))
            assertTrue(batch.isComplete)
            val items = batch.takeComplete()
            assertEquals(listOf("first", "second"), items.map { it.token!!.accountLabel })
            assertEquals(0, batch.received)
            items.forEach { it.close() }
        }
    }

    @Test fun `mixed batch and conflicting index do not modify accumulated batch`() {
        MigrationBatch().use { batch ->
            batch.add(page(2, 0))
            assertFailsWith<ImportException> { batch.add(page(2, 1, id = 43)) }
            assertFailsWith<ImportException> { batch.add(page(2, 0, name = "different")) }
            assertFailsWith<ImportException> { batch.add(page(3, 1)) }
            assertEquals(1, batch.received)
            batch.add(page(2, 1))
            batch.takeComplete().forEach { it.close() }
        }
    }

    @Test fun `cancel clears held secrets`() {
        val first = page()
        val batch = MigrationBatch()
        batch.add(first)
        batch.close()
        assertEquals(0, batch.received)
        assertFailsWith<IllegalStateException> { first.items[0].token!!.secret.useBytes { it.size } }
    }

    @Test fun `same page object cannot close the retained secret on repeat submission`() {
        MigrationBatch().use { batch ->
            val first = page()
            batch.add(first)
            batch.add(first)
            assertEquals(1, batch.received)
            batch.takeComplete().forEach { item ->
                item.token!!.secret.useBytes { assertEquals(20, it.size) }
                item.close()
            }
        }
    }

    @Test fun `negative signed batch id accepted`() { page(id = -2).use { assertEquals(-2, it.batchId) } }

    @Test fun `unknown fields skipped without changing known data`() {
        GoogleMigration.parse(uri(payload() + blob(20, byteArrayOf(1, 2, 3)) + int(21, 88))).use { assertEquals(1, it.items.size) }
    }

    @TestFactory fun malformedPayloads() = listOf(
        byteArrayOf(), byteArrayOf(0), byteArrayOf(10, 127, 1), ByteArray(11) { 0x80.toByte() },
        payload(version = 2), payload(version = 4294967297L), payload(total = 0), payload(total = 101),
        payload(index = -1), payload(index = 1), payload(items = emptyList()),
        payload() + int(2, 1), payload() + byteArrayOf(0x13), payload() + byteArrayOf(0x80.toByte()),
        payload(items = listOf(item() + blob(1, ByteArray(20)))),
    ).mapIndexed { index, bytes -> dynamicTest("Reject malformed migration $index") {
        val error = assertFailsWith<ImportException> { GoogleMigration.parse(uri(bytes)) }
        assertNull(error.cause)
        assertFalse(error.toString().contains("alex"))
    } }

    @Test fun `resource limits apply across pages`() {
        val tiny = item(name = "a")
        MigrationBatch().use { batch ->
            repeat(3) { batch.add(GoogleMigration.parse(uri(payload(4, it.toLong(), items = List(300) { tiny })))) }
            assertFailsWith<ImportException> { batch.add(GoogleMigration.parse(uri(payload(4, 3, items = List(300) { tiny })))) }
            assertEquals(3, batch.received)
        }
    }
}
