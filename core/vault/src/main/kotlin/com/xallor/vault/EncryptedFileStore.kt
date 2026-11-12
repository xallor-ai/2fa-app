package com.xallor.vault

import com.xallor.crypto.Envelope
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.AccessDeniedException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Owns one unlocked key session. Only ciphertext and an empty lock file touch disk.
 * The codec/domain layer must validate the proposed document before calling commit.
 * Reader owns the returned plaintext; update callback borrows its argument only.
 */
class EncryptedFileStore(
    path: Path,
    key: ByteArray,
    private val context: String,
    private val beforeAtomicReplace: () -> Unit = {},
    private val atomicReplace: (Path, Path) -> Unit = { source, target -> Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING); Unit },
) : Closeable {
    private val file = path.toAbsolutePath().normalize()
    private var sessionKey: ByteArray? = key.copyOf()
    private val keyGuard = Any()
    private val commitGate = Any()
    @Volatile private var closed = false

    init {
        require(key.size == 32) { "Invalid key size" }
        require(context.isNotEmpty()) { "Missing context" }
        Files.createDirectories(file.parent)
    }

    @Synchronized fun read(): ByteArray? = withFileLock { readUnlocked() }

    /** Read related objects under the cross-process lock. Callback borrows plaintext; it is cleared on return. */
    @Synchronized fun <T> inspect(read: (ByteArray?) -> T): T = withFileLock {
        val raw = readUnlocked()
        try { read(raw) } finally { raw?.fill(0) }
    }

    /** A read-modify-write transaction, serialized across instances and processes. */
    @Synchronized fun update(change: (ByteArray?) -> ByteArray) {
        withFileLock {
            val old = readUnlocked()
            var next: ByteArray? = null
            try {
                next = change(old)
                val key = copyKey()
                val encrypted = try { Envelope.seal(next, key, context) } finally { key.fill(0) }
                val temporary = Files.createTempFile(file.parent, ".${file.fileName}-", ".tmp")
                try {
                    FileChannel.open(temporary, WRITE).use { channel ->
                        val buffer = ByteBuffer.wrap(encrypted)
                        while (buffer.hasRemaining()) channel.write(buffer)
                        channel.force(true)
                    }
                    beforeAtomicReplace()
                    // Fail closed if atomic replacement is unavailable; no non-atomic fallback.
                    replaceAtomically(temporary)
                } finally { Files.deleteIfExists(temporary); encrypted.fill(0) }
            } finally { old?.fill(0); next?.fill(0) }
        }
    }

    private fun readUnlocked(): ByteArray? {
        requireOpen()
        if (!Files.exists(file)) return null
        if (Files.size(file) > Envelope.MAX_PLAINTEXT + 1024) throw IllegalStateException("Vault exceeds size limit")
        val encrypted = Files.readAllBytes(file)
        var key: ByteArray? = null
        var plaintext: ByteArray? = null
        return try {
            key = copyKey()
            plaintext = Envelope.open(encrypted, key, context)
            requireOpen()
            plaintext.also { plaintext = null }
        } finally { encrypted.fill(0); key?.fill(0); plaintext?.fill(0) }
    }

    private fun <T> withFileLock(block: () -> T): T {
        requireOpen()
        return locks.computeIfAbsent(file) { ReentrantLock() }.withLock {
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), CREATE, WRITE).use { channel ->
                channel.lock().use { block() }
            }
        }
    }

    private fun requireOpen() { check(!closed) { "Vault is locked" } }
    private fun copyKey(): ByteArray = synchronized(keyGuard) { requireOpen(); checkNotNull(sessionKey).copyOf() }
    override fun close() {
        // Do not wait for bulk I/O/crypto. A commit already inside the gate linearizes first;
        // all others are rejected after close, including operations paused just before replacement.
        synchronized(commitGate) { closed = true }
        synchronized(keyGuard) { sessionKey?.fill(0); sessionKey = null }
    }

    private fun replaceAtomically(temporary: Path) {
        for (attempt in 0..3) {
            try {
                synchronized(commitGate) { requireOpen(); atomicReplace(temporary, file) }
                return
            } catch (failure: AccessDeniedException) {
                // A short external sharing lock can deny replacement on Windows. Retry only the
                // same atomic rename, never re-run the transaction or delete the old destination.
                if (attempt == 3 || !Files.exists(temporary)) throw failure
                Thread.sleep(10L shl attempt)
            }
        }
    }

    companion object { private val locks = ConcurrentHashMap<Path, ReentrantLock>() }
}

