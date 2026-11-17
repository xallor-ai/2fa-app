package com.xallor.client

import com.xallor.protocol.AccountScope
import com.xallor.protocol.SyncHead
import com.xallor.protocol.SyncVersion
import com.xallor.sync.SyncDocument
import com.xallor.vault.VaultDocument
import java.util.UUID
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CloudVaultSnapshotTest {
    @Test fun `closing an empty snapshot rejects copies and preserves already owned copies`() {
        val scope = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        val head = SyncHead(scope, SyncVersion(UUID.randomUUID().toString(), 1, 1), true)
        val snapshot = CloudVaultSnapshot(head, SyncDocument(VaultDocument()))
        snapshot.copyDocument().use { owned ->
            snapshot.close()
            snapshot.close()
            assertFailsWith<IllegalStateException> { snapshot.copyDocument() }
            assertEquals(0, owned.vault.entries.size)
        }
    }
}
