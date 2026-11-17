package com.xallor.vault

import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock

/**
 * Bounded process-local exclusion for historical journal paths. Collisions may
 * serialize unrelated paths; the OS file lock still provides cross-process exclusion.
 * Never retire a stripe on session close: another instance may hold or await it.
 */
internal class PathLockStripes {
    private val locks = Array(256) { ReentrantLock() }

    fun forPath(path: Path): ReentrantLock {
        // Use Path equality/hash semantics (including case folding on Windows).
        val hash = path.toAbsolutePath().normalize().hashCode()
        return locks[(hash xor (hash ushr 16)) and (locks.size - 1)]
    }
}
