package com.xallor.vault

import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * One mutex per active path, without retaining historical journal paths. Both owners and
 * waiters keep a reference until they leave withLock; no bare mutex escapes this registry.
 * Different paths never share a mutex. OS file locks still provide cross-process exclusion;
 * callers must retain their logical lock order for genuinely nested file operations.
 */
internal class PathLockRegistry {
    private class Entry(val mutex: ReentrantLock = ReentrantLock(), var users: Int = 0)
    private val entries = mutableMapOf<Path, Entry>()

    fun <T> withLock(path: Path, block: () -> T): T {
        // Preserve Path equality/hash semantics, including Windows case folding.
        val normalized = path.toAbsolutePath().normalize()
        val entry = synchronized(entries) {
            entries.getOrPut(normalized) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock(block)
        } finally {
            // Unlock before retirement. A registered waiter prevents removal, including
            // when an owner fails while acquiring the OS lock or running its callback.
            synchronized(entries) {
                check(entries[normalized] === entry)
                entry.users--
                if (entry.users == 0) entries.remove(normalized)
            }
        }
    }
}
