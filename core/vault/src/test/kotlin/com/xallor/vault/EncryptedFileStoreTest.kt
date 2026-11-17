package com.xallor.vault

import com.xallor.crypto.Envelope
import com.xallor.crypto.EnvelopeException
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.AccessDeniedException
import java.nio.file.StandardCopyOption.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import kotlin.test.*

/** Real temporary filesystem and encryption, fault hook only where explicitly stated. */
class EncryptedFileStoreTest {
    @TempDir lateinit var directory: Path
    private val key = Envelope.randomKey()
    private val context = "xallor:local:test"
    private fun store(fault: () -> Unit = {}) = EncryptedFileStore(directory.resolve("vault.bin"), key, context, fault)

    @Test fun `unrelated paths sharing a historical stripe cannot block each other`() {
        fun historicalBucket(path: Path): Int {
            val hash = path.toAbsolutePath().normalize().hashCode()
            return (hash xor (hash ushr 16)) and 255
        }
        val outer = directory.resolve("outer.bin")
        val independent = (0..16384).asSequence().map { directory.resolve("inner-$it.bin") }
            .first { historicalBucket(it) == historicalBucket(outer) }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            EncryptedFileStore(outer, key, context).use { a ->
                EncryptedFileStore(independent, key, context).use { b ->
                    val held = pool.submit<Int> { a.inspect {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        1
                    } }
                    try {
                        assertTrue(entered.await(5, TimeUnit.SECONDS))
                        assertNull(pool.submit<ByteArray?> { b.read() }.get(2, TimeUnit.SECONDS))
                    } finally {
                        release.countDown()
                        assertEquals(1, held.get(5, TimeUnit.SECONDS))
                    }
                }
            }
        } finally {
            release.countDown()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun `temporary rename denial retries commit only and permanent denial preserves old file`() {
        val path = directory.resolve("vault.bin")
        store().use { it.update { "0".toByteArray() } }
        var attempts = 0
        var transformations = 0
        EncryptedFileStore(path, key, context, atomicReplace = { source, target ->
            if (++attempts < 3) throw AccessDeniedException(source.toString())
            Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING)
        }).use { db -> db.update { transformations++; "1".toByteArray() } }
        assertEquals(1, transformations)
        assertEquals(3, attempts)
        val before = Files.readAllBytes(path)
        EncryptedFileStore(path, key, context, atomicReplace = { source, _ -> throw AccessDeniedException(source.toString()) }).use { db ->
            assertFailsWith<AccessDeniedException> { db.update { "never-committed".toByteArray() } }
        }
        assertContentEquals(before, Files.readAllBytes(path))
        store().use { assertEquals("1", it.read()!!.toString(Charsets.UTF_8)) }
    }

    @Test fun `closing during pending write returns promptly and prevents late commit`() {
        store().use { it.update { "original".toByteArray() } }
        val before = Files.readAllBytes(directory.resolve("vault.bin"))
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val active = store { waiting.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val write = pool.submit { active.update { "late-update".toByteArray() } }
            assertTrue(waiting.await(10, TimeUnit.SECONDS))
            pool.submit { active.close() }.get(1, TimeUnit.SECONDS)
            release.countDown()
            val failure = assertFailsWith<ExecutionException> { write.get(10, TimeUnit.SECONDS) }
            assertTrue(failure.cause is IllegalStateException)
            assertContentEquals(before, Files.readAllBytes(directory.resolve("vault.bin")))
            store().use { assertEquals("original", it.read()!!.toString(Charsets.UTF_8)) }
            Files.list(directory).use { assertEquals(2L, it.count()) }
        } finally { release.countDown(); active.close(); pool.shutdownNow() }
    }

    @Test fun `close reopen persists ciphertext and locked access rejected`() {
        val initial = store()
        assertNull(initial.read())
        initial.update { "secret-content-test-fixture".toByteArray() }
        initial.close()
        assertFailsWith<IllegalStateException> { initial.read() }
        assertFailsWith<IllegalStateException> { initial.update { byteArrayOf() } }
        store().use { assertEquals("secret-content-test-fixture", it.read()!!.toString(Charsets.UTF_8)) }
        Files.list(directory).use { files -> files.forEach { file ->
            assertFalse(Files.readAllBytes(file).toString(Charsets.ISO_8859_1).contains("secret-content"))
        } }
    }

    @Test fun `injected failure after fsync before replace preserves previous ciphertext`() {
        store().use { it.update { "original".toByteArray() } }
        val before = Files.readAllBytes(directory.resolve("vault.bin"))
        store { throw IOException("simulated disk failure") }.use {
            assertFailsWith<IOException> { it.update { "replacement".toByteArray() } }
        }
        assertContentEquals(before, Files.readAllBytes(directory.resolve("vault.bin")))
        store().use { assertEquals("original", it.read()!!.toString(Charsets.UTF_8)) }
        Files.list(directory).use { files -> assertEquals(2L, files.count()) }
    }

    @Test fun `damaged file not overwritten or treated as empty`() {
        store().use { it.update { "original".toByteArray() } }
        val path = directory.resolve("vault.bin")
        val damaged = Files.readAllBytes(path).apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        Files.write(path, damaged)
        store().use {
            assertFailsWith<EnvelopeException> { it.update { error("Must never get corrupt document") } }
        }
        assertContentEquals(damaged, Files.readAllBytes(path))
    }

    @Test fun `concurrent stores serialize read modify write without lost updates`() {
        store().use { it.update { "0".toByteArray() } }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..400).map {
                pool.submit { store().use { db -> db.update { bytes ->
                    (bytes!!.toString(Charsets.UTF_8).toInt() + 1).toString().toByteArray()
                } } }
            }
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow() }
        store().use { assertEquals("400", it.read()!!.toString(Charsets.UTF_8)) }
    }

    @Test fun `closing an instance during path churn preserves exclusion for active and newly opened stores`() {
        store().use { it.update { "0".toByteArray() } }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val contenderStarted = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val active = store()
        val retired = store()
        try {
            retired.read()
            repeat(512) { index ->
                EncryptedFileStore(directory.resolve("journal-$index.bin"), key, context).use { it.read() }
            }
            val first = pool.submit {
                active.update { bytes ->
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    (bytes!!.toString(Charsets.UTF_8).toInt() + 1).toString().toByteArray()
                }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            // Retiring another session must not evict the lock held by the active transaction.
            retired.close()
            val second = pool.submit {
                contenderStarted.countDown()
                EncryptedFileStore(directory.resolve("child/../vault.bin"), key, context).use { db ->
                    db.update { bytes ->
                        (bytes!!.toString(Charsets.UTF_8).toInt() + 1).toString().toByteArray()
                    }
                }
            }
            assertTrue(contenderStarted.await(10, TimeUnit.SECONDS))
            // A removed per-path lock lets this operation fail with OverlappingFileLockException.
            assertFailsWith<java.util.concurrent.TimeoutException> { second.get(200, TimeUnit.MILLISECONDS) }
            release.countDown()
            first.get(10, TimeUnit.SECONDS)
            second.get(10, TimeUnit.SECONDS)
            store().use { assertEquals("2", it.read()!!.toString(Charsets.UTF_8)) }
        } finally {
            release.countDown()
            active.close()
            retired.close()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test fun `failed transformation clears borrowed buffers and leaves file unchanged`() {
        store().use { db ->
            db.update { "original".toByteArray() }
            var borrowed: ByteArray? = null
            assertFailsWith<IllegalArgumentException> {
                db.update { borrowed = it; throw IllegalArgumentException("Invalid document") }
            }
            assertTrue(borrowed!!.all { it == 0.toByte() })
            assertEquals("original", db.read()!!.toString(Charsets.UTF_8))
        }
    }
}
