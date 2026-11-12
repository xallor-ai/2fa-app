package com.xallor.sync

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.util.UUID
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Private storage selection only; never contains a key or an account identifier. */
class VaultLocations(root: Path) {
    private val home = root.toAbsolutePath().normalize()
    private val pointer = home.resolve("active-vault")
    private val generations = home.resolve("vault-generations")

    init {
        Files.createDirectories(home)
        check(!Files.isSymbolicLink(home)) { "Invalid vault directory" }
    }

    @ConsistentCopyVisibility
    data class Selection internal constructor(val directory: Path, internal val id: String)

    /** Opaque compare-and-swap anchor for an unreadable selector, never a usable vault path. */
    class RecoveryPoint internal constructor(internal val home: Path, internal val fingerprint: String) {
        override fun toString() = "RecoveryPoint([REDACTED])"
    }

    /** A damaged/missing established selector must never resurrect an older vault. */
    fun current(): Selection = locked { readSelection() }

    /** Explicit recovery only. Does not choose an old generation, rewrite a pointer, or read any vault. */
    fun captureDamagedSelection(): RecoveryPoint = locked {
        check(runCatching { readSelection() }.isFailure) { "Vault selection is valid" }
        if (Files.exists(generations, NOFOLLOW_LINKS)) requireDirectory(generations)
        val record = selectorRecord()
        try { RecoveryPoint(home, digest(record)) } finally { record.fill(0) }
    }

    internal fun allocateRepair(point: RecoveryPoint): Selection = locked {
        val record = requireDamage(point)
        try {
            val candidate = createCandidate()
            // Preserve the exact prior selector before activation; missing is an explicit record too.
            FileChannel.open(candidate.directory.resolve(RETAINED_SELECTOR), CREATE_NEW, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(record)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            candidate
        } finally { record.fill(0) }
    }

    internal fun activateRepair(point: RecoveryPoint, candidate: Selection, commit: (() -> Unit) -> Unit) = locked {
        val record = requireDamage(point)
        try {
            requireCandidate(candidate)
            val retained = readBounded(candidate.directory.resolve(RETAINED_SELECTOR), MAX_SELECTOR_BYTES + RECORD_PREFIX.size + 1)
            try { check(MessageDigest.isEqual(record, retained)) { "Retained selection changed" } }
            finally { retained.fill(0) }
            commit { writePointer(candidate.id) }
        } finally { record.fill(0) }
    }

    private fun requireDamage(point: RecoveryPoint): ByteArray {
        check(point.home == home) { "Recovery belongs to another directory" }
        check(runCatching { readSelection() }.isFailure) { "Vault selection has changed" }
        val record = selectorRecord()
        try { check(digest(record) == point.fingerprint) { "Vault selection has changed" }; return record }
        catch (failure: Throwable) { record.fill(0); throw failure }
    }

    private fun selectorRecord(): ByteArray {
        if (!Files.exists(pointer, NOFOLLOW_LINKS)) return RECORD_PREFIX + byteArrayOf(0)
        val raw = readBounded(pointer, MAX_SELECTOR_BYTES)
        return try { RECORD_PREFIX + byteArrayOf(1) + raw } finally { raw.fill(0) }
    }

    private fun readBounded(path: Path, limit: Int): ByteArray {
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= limit) { "Invalid recovery selection file" }
        val bytes = ByteArray(limit + 1)
        try {
            val used = Files.newInputStream(path).use { input ->
                var count = 0
                while (count < bytes.size) {
                    val next = input.read(bytes, count, bytes.size - count)
                    if (next < 0) break
                    count += next
                }
                count
            }
            check(used <= limit) { "Invalid recovery selection file" }
            return bytes.copyOf(used)
        } finally { bytes.fill(0) }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun allocate(expected: Selection? = null): Pair<Selection, Selection> = locked {
        val previous = readSelection()
        check(expected == null || previous == expected) { "Vault selection has changed" }
        // Establish legacy selection BEFORE creating staging directories. A crash here
        // continues to select the original root; a later lost pointer fails closed.
        if (!Files.exists(pointer, NOFOLLOW_LINKS)) writePointer("legacy")
        previous to createCandidate()
    }

    private fun createCandidate(): Selection {
        if (Files.exists(generations, NOFOLLOW_LINKS)) requireDirectory(generations)
        else Files.createDirectory(generations)
        val id = UUID.randomUUID().toString()
        val candidate = generations.resolve(id)
        Files.createDirectory(candidate)
        return Selection(candidate, id)
    }

    internal fun activate(previous: Selection, candidate: Selection, commit: (() -> Unit) -> Unit) = locked {
        check(readSelection() == previous) { "Vault selection has changed" }
        requireCandidate(candidate)
        // The caller's cancellation gate covers this short final write, not bulk crypto.
        commit { writePointer(candidate.id) }
    }

    private fun requireCandidate(candidate: Selection) {
        check(candidate.id != "legacy" && candidate.directory == resolve(candidate.id)) { "Invalid replacement" }
        requireDirectory(generations); requireDirectory(candidate.directory)
    }

    private fun readSelection(): Selection {
        if (!Files.exists(pointer, NOFOLLOW_LINKS)) {
            check(!Files.exists(generations, NOFOLLOW_LINKS)) { "Vault selection is missing" }
            return Selection(home, "legacy")
        }
        check(Files.isRegularFile(pointer, NOFOLLOW_LINKS) && Files.size(pointer) <= 80) { "Invalid vault selection" }
        val bytes = ByteArray(81)
        val length = Files.newInputStream(pointer).use { input ->
            var used = 0
            while (used < bytes.size) {
                val count = input.read(bytes, used, bytes.size - used)
                if (count < 0) break
                used += count
            }
            used
        }
        check(length <= 80) { "Invalid vault selection" }
        val text = String(bytes, 0, length, Charsets.US_ASCII)
        check(text.startsWith(HEADER) && text.endsWith("\n")) { "Invalid vault selection" }
        val id = text.removePrefix(HEADER).removeSuffix("\n")
        val directory = resolve(id)
        if (id != "legacy") { requireDirectory(generations); requireDirectory(directory) }
        return Selection(directory, id)
    }

    private fun resolve(id: String): Path {
        if (id == "legacy") return home
        check(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "Invalid vault selection" }
        return generations.resolve(id)
    }

    private fun requireDirectory(path: Path) {
        check(Files.isDirectory(path, NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) { "Vault directory is missing or invalid" }
    }

    private fun writePointer(id: String) {
        val temporary = Files.createTempFile(home, ".active-vault-", ".tmp")
        var moved = false
        try {
            FileChannel.open(temporary, WRITE).use { channel ->
                val bytes = ByteBuffer.wrap((HEADER + id + "\n").toByteArray(Charsets.US_ASCII))
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            // No delete/copy fallback: readers see either complete selection.
            Files.move(temporary, pointer, ATOMIC_MOVE, REPLACE_EXISTING)
            moved = true
        } finally { if (!moved) Files.deleteIfExists(temporary) }
    }

    private fun <T> locked(action: () -> T): T = locks.computeIfAbsent(home) { ReentrantLock() }.withLock {
        FileChannel.open(home.resolve("active-vault.lock"), CREATE, WRITE).use { it.lock().use { action() } }
    }

    companion object {
        private const val HEADER = "XALLOR-VAULT-ROOT-1\n"
        private const val MAX_SELECTOR_BYTES = 65536
        internal const val RETAINED_SELECTOR = "retained-selection.bin"
        private val RECORD_PREFIX = "XALLOR-RETAINED-SELECTOR-1\n".toByteArray(Charsets.US_ASCII)
        private val locks = ConcurrentHashMap<Path, ReentrantLock>()
    }
}
