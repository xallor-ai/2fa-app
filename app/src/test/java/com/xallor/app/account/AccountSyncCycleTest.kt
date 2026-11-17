package com.xallor.app.account

import com.xallor.account.AccountLocalState
import com.xallor.account.AccountVaultKey
import com.xallor.protocol.AccountScope
import com.xallor.sync.*
import com.xallor.vault.*
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class AccountSyncCycleTest {
    @TempDir lateinit var directory: Path
    private val key = ByteArray(32) { 7 }

    private inner class Session(val reconcile: (SyncJournalStore) -> Unit = {}) : AutoSyncAccountSession {
        override val value = AccountLocalState()
        var closed = false
        var networks = 0
        override fun active() { check(!closed) }
        override fun <T> withJournal(block: (SyncJournalStore) -> T): T =
            SyncJournalStore(directory.resolve("journal"), key).use(block)
        override fun reconcileBinding(journal: SyncJournalStore) = reconcile(journal)
        override fun pendingCloud(scope: AccountScope): PendingCloudUi? { networks++; error("No account") }
        override fun remote(root: AccountVaultKey): SyncRemote { networks++; error("No account") }
        override fun close() { closed = true; value.close() }
    }
    private fun initialize() = SyncJournalStore(directory.resolve("journal"), key).use { it.initialize(VaultDocument()) }

    @Test fun `logged out cycle only reconciles local storage and closes its session`(): Unit = runBlocking {
        initialize()
        var reconciled = false
        val session = Session { reconciled = true }
        val cycle = AccountSyncCycle(Mutex(), { session }, { VaultTime(1000,1000,"fixture") }, Dispatchers.Unconfined)
        val result = cycle.run {}
        assertEquals(SyncRunResult.DISABLED, result.result)
        assertNull(result.failure)
        assertTrue(reconciled)
        assertTrue(session.closed)
        assertEquals(0, session.networks)
    }

    @Test fun `failure after a journal change retains notification and closes the account`(): Unit = runBlocking {
        initialize()
        val session = Session { journal ->
            journal.updateLocal { it.copyOwned(groups = listOf(TokenGroup(name = "public fixture"))) }
            throw IOException("Public fixture read failure")
        }
        val result = AccountSyncCycle(Mutex(), { session }, { VaultTime(1000,1000,"fixture") }, Dispatchers.Unconfined).run {}
        assertTrue(result.changed)
        assertInstanceOf(IOException::class.java, result.failure)
        assertTrue(session.closed)
    }

    @Test fun `foreground mutex prevents worker allocation and cancelled checkpoints do not open a session`(): Unit = runBlocking {
        initialize()
        val operations = Mutex(locked = true)
        var opened = 0
        val cycle = AccountSyncCycle(operations, { opened++; Session() }, { VaultTime(1000,1000,"fixture") }, Dispatchers.Unconfined)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { cycle.run {} }
        assertEquals(0, opened)
        operations.unlock()
        assertEquals(SyncRunResult.DISABLED, pending.await().result)
        assertEquals(1, opened)
        try {
            cycle.run { throw CancellationException("Public fixture cancelled") }
            fail<Unit>("Cancelled checkpoint must not return an update")
        } catch (_: CancellationException) { }
        assertEquals(1, opened)
    }
}
