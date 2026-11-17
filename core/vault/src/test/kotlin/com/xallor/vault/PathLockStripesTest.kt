package com.xallor.vault

import java.nio.file.Paths
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.test.*

class PathLockStripesTest {
    @Test fun `path churn has a fixed lock budget and equivalent paths retain the same lock`() {
        val stripes = PathLockStripes()
        val retained = stripes.forPath(Paths.get("journals", "stable.bin"))
        val identities = Collections.newSetFromMap(IdentityHashMap<ReentrantLock, Boolean>())
        repeat(16_384) { index ->
            identities.add(stripes.forPath(Paths.get("journals", "$index.bin")))
        }
        assertTrue(identities.size <= 256, "Unique paths must not retain unbounded locks")
        assertSame(retained, stripes.forPath(Paths.get("journals", "child", "..", "stable.bin")))
        assertSame(retained, stripes.forPath(Paths.get("journals", "stable.bin").toAbsolutePath()))
    }
}
