package com.xallor.sync

import com.xallor.protocol.*
import java.util.UUID
import org.junit.jupiter.api.Test
import kotlin.test.*

class JournalRecordTest {
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private val version = SyncVersion(id(1), 1, 0)
    private val scope = AccountScope(id(2), id(3))
    private fun ref(kind: BlobKind, n: Int = 5) = BlobRef(id(n), "ab".repeat(32), kind)

    @Test fun `strict encrypted record codec round trips full metadata and refuses hostile input`() {
        val baseline = BaselineRef(version, ref(BlobKind.SNAPSHOT))
        val pending = QueuedRef(version, id(6), ref(BlobKind.SNAPSHOT, 7), ref(BlobKind.UPLOAD, 8), 9)
        val record = JournalRecord(localRevision = 9, local = ref(BlobKind.LOCAL, 9),
            binding = Binding(scope, true, id(4), baseline, version, pending))
        val bytes = JournalCodec.encode(record)
        assertEquals(record, JournalCodec.decode(bytes)); assertEquals(4, record.refs().size)
        val text = bytes.toString(Charsets.UTF_8)
        for (bad in listOf("secret", "{}", text.dropLast(1) + ",\"unknown\":true}",
            text.dropLast(1) + ",\"version\":2}", text.replace("\"localRevision\":9", "\"localRevision\":-1"))) {
            assertEquals("Invalid encrypted sync journal", assertFailsWith<JournalFormatException> { JournalCodec.decode(bad.toByteArray()) }.message)
        }
        assertFailsWith<JournalFormatException> { JournalCodec.decode(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertFailsWith<JournalFormatException> { JournalCodec.decode(ByteArray(16385)) }
    }

    @Test fun `references reject invalid paths kinds digests and inconsistent baselines or queues`() {
        assertFailsWith<IllegalArgumentException> { BlobRef("../other", "ab".repeat(32), BlobKind.LOCAL) }
        assertFailsWith<IllegalArgumentException> { BlobRef("1-1-1-1-1", "ab".repeat(32), BlobKind.LOCAL) }
        assertFailsWith<IllegalArgumentException> { BlobRef(id(1), "invalid", BlobKind.LOCAL) }
        assertFailsWith<IllegalArgumentException> { BaselineRef(version, ref(BlobKind.LOCAL)) }
        assertFailsWith<IllegalArgumentException> { QueuedRef(version, id(1), ref(BlobKind.UPLOAD), ref(BlobKind.UPLOAD), 1) }
        assertFailsWith<IllegalArgumentException> { QueuedRef(version.copy(revision = Long.MAX_VALUE), id(1), ref(BlobKind.SNAPSHOT), ref(BlobKind.UPLOAD), 1) }
        assertFailsWith<IllegalArgumentException> { QueuedRef(version.copy(revision = MAX_JSON_SAFE_INTEGER), id(1), ref(BlobKind.SNAPSHOT), ref(BlobKind.UPLOAD), 1) }
        assertFailsWith<IllegalArgumentException> { JournalRecord(localRevision = 0, local = ref(BlobKind.SNAPSHOT)) }
        assertFailsWith<IllegalArgumentException> { JournalRecord(version = 2, localRevision = 0, local = ref(BlobKind.LOCAL)) }
        val base = BaselineRef(version, ref(BlobKind.SNAPSHOT))
        val pending = QueuedRef(version, id(1), ref(BlobKind.SNAPSHOT), ref(BlobKind.UPLOAD), 1)
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(1), baseline = base) }
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(1), baseline = base, observed = version.copy(epoch = 2)) }
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(1), baseline = base.copy(version = version.copy(revision = 1)), observed = version) }
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(1), observed = version, pending = pending) }
        assertFailsWith<IllegalArgumentException> { Binding(scope, true, id(1), base, version, pending.copy(expected = version.copy(revision = 1))) }
        assertFailsWith<IllegalStateException> { nextRevision(Long.MAX_VALUE) }
    }
}
