package com.xallor.app.transfer

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ExpiringQrFilesTest {
    @TempDir lateinit var temporary: File
    private var time = QrTime(7, 10_000, 1_000_000)
    private fun store() = ExpiringQrFiles(File(temporary, "qr")) { time }
    private fun image(files: ExpiringQrFiles) = files.create { it.write(byteArrayOf(1, 2, 3)); true }

    @Test fun lifetimeAndExactBoundarySurviveReopening() {
        val name = image(store())
        time = time.copy(elapsed = 39_999, wall = 1_029_999)
        assertArrayEquals(byteArrayOf(1, 2, 3), store().withLiveFile(name) { it.readBytes() })
        time = time.copy(elapsed = 40_000, wall = 1_030_000)
        assertThrows(FileNotFoundException::class.java) { store().withLiveFile(name) { it.readBytes() } }
        assertFalse(File(temporary, "qr/$name").exists())
    }

    @Test fun rebootAndEitherClockRollbackOrForwardExpireClosed() {
        val issued = time
        for (changed in listOf(issued.copy(boot = 8), issued.copy(elapsed = 9999),
            issued.copy(wall = 999_999), issued.copy(wall = 1_030_000), issued.copy(elapsed = 40_000))) {
            time = issued
            val name = image(store())
            time = changed
            assertThrows(FileNotFoundException::class.java) { store().withLiveFile(name) { it.length() } }
        }
    }

    @Test fun fileTimestampsCannotExtendTheLease() {
        val name = image(store())
        assertTrue(File(temporary, "qr/$name").setLastModified(System.currentTimeMillis() + 86_400_000L))
        time = time.copy(elapsed = 40_000)
        assertThrows(FileNotFoundException::class.java) { store().withLiveFile(name) { it.readBytes() } }
    }

    @Test fun rejectedEncodingAndOversizedWritesLeaveNoFiles() {
        assertThrows(IOException::class.java) { store().create { it.write(1); false } }
        assertThrows(IOException::class.java) { store().create { throw IOException("public failure") } }
        assertThrows(IOException::class.java) { store().create { true } }
        assertThrows(IOException::class.java) { store().create { it.write(ByteArray(ExpiringQrFiles.MAX_BYTES.toInt() + 1)); true } }
        assertEquals(0, File(temporary, "qr").listFiles()!!.size)
    }

    @Test fun startupCleanupRemovesPendingMalformedAndExpiredButKeepsLiveAndOutside() {
        val expired = image(store())
        time = time.copy(elapsed = 40_000, wall = 1_030_000)
        // create() also cleans old entries; explicitly recreate the old filename to model a leftover.
        val fresh = image(store())
        File(temporary, "qr/$expired").writeBytes(byteArrayOf(1))
        File(temporary, "qr/orphan.pending").writeBytes(byteArrayOf(1))
        File(temporary, "qr/invalid.png").writeBytes(byteArrayOf(1))
        val outside = File(temporary, "outside.png").apply { writeBytes(byteArrayOf(4)) }
        store().cleanup()
        assertEquals(setOf(fresh), File(temporary, "qr").listFiles()!!.map { it.name }.toSet())
        assertArrayEquals(byteArrayOf(4), outside.readBytes())
    }

    @Test fun malformedNamesAndTraversalNeverReachOutsideCache() {
        val outside = File(temporary, "outside.png").apply { writeBytes(byteArrayOf(4)) }
        for (name in listOf("../outside.png", outside.absolutePath, "invalid.png", "a".repeat(129),
            "00000000-0000-0000-0000-000000000000_7_9999999999999999999_1000000.png")) {
            assertThrows(FileNotFoundException::class.java) { store().withLiveFile(name) { it.readBytes() } }
            store().discard(name)
        }
        assertArrayEquals(byteArrayOf(4), outside.readBytes())
    }

    @Test fun publishedSizeIsCheckedAndRandomNamesDoNotCollide() {
        val first = image(store()); val second = image(store())
        assertNotEquals(first, second)
        File(temporary, "qr/$first").writeBytes(byteArrayOf())
        assertThrows(FileNotFoundException::class.java) { store().withLiveFile(first) { it.length() } }
        assertEquals(3L, store().withLiveFile(second) { it.length() })
    }
}
