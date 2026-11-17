package com.xallor.app

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountLocalCodec
import com.xallor.account.AccountLocalState
import com.xallor.app.account.AccountController
import com.xallor.protocol.AccountScope
import com.xallor.sync.SyncJournalStore
import com.xallor.vault.EncryptedFileStore
import com.xallor.vault.VaultDocument
import com.xallor.vault.VaultTime
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Uses real encrypted persistence and automatic local binding reconciliation; no backend fixture. */
@RunWith(AndroidJUnit4::class)
class AccountSyncHoldLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun await(condition: () -> Boolean) = runBlocking {
        withTimeout(15_000) { while (!condition()) delay(20) }
    }

    @Test fun failedSyncSettingSaveResumesSchedulingAfterValidReadback() = failedSave(false)
    @Test fun failedLogoutSaveResumesSchedulingWithoutCallingSuccess() = failedSave(true)

    private fun failedSave(logout: Boolean) {
        val directory = context.cacheDir.resolve("sync-hold-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = directory
        }
        val parent = SupervisorJob()
        val key = ByteArray(32) { 17 }
        val failNextSave = AtomicBoolean(false)
        val controller = AccountController(isolated, CoroutineScope(parent + Dispatchers.Main.immediate), directory,
            accountStoreFactory = { path, material ->
                EncryptedFileStore(path, material, "xallor:account-local:v1", beforeAtomicReplace = {
                    if (failNextSave.compareAndSet(true, false)) throw IOException("injected account save failure")
                })
            })
        val account = directory.resolve("account.bin")
        val staleBinding = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        var successCalled = false
        val callbackOffMain = AtomicBoolean(false)
        try {
            EncryptedFileStore(account.toPath(), key, "xallor:account-local:v1").use { db ->
                AccountLocalState().use { original -> db.update { AccountLocalCodec.encode(original) } }
            }
            SyncJournalStore(directory.resolve("vault-state").toPath(), key).use { journal ->
                VaultDocument().use { journal.initialize(it) }
                journal.bind(staleBinding)
            }
            val ciphertext = account.readBytes()
            main { controller.attach(key) }
            await { controller.state.value.ready }
            main {
                controller.vaultReady({ VaultTime(1000, 1000, "hold-test") }, {
                    if (Looper.myLooper() != Looper.getMainLooper()) callbackOffMain.set(true)
                }, wake = false)
                failNextSave.set(true)
                if (logout) controller.logout { successCalled = true } else controller.sync(false)
            }
            await { !controller.state.value.busy }
            assertFalse(failNextSave.get())
            assertTrue(controller.state.value.ready)
            assertTrue(controller.state.value.syncEnabled)
            assertNotNull(controller.state.value.error)
            assertFalse(successCalled)
            assertArrayEquals(ciphertext, account.readBytes())
            // Only the automatic scheduler can remove this binding: the failed foreground
            // operation skips reconciliation, while its successful readback retains ready=true.
            await {
                SyncJournalStore(directory.resolve("vault-state").toPath(), key).use { it.status().scope == null }
            }
            // A later ordinary local publication must also be able to wake the scheduler.
            SyncJournalStore(directory.resolve("vault-state").toPath(), key).use { journal ->
                journal.bind(staleBinding)
                journal.updateLocal { it.copyOwned() }
            }
            main { controller.vaultReady({ VaultTime(2000, 2000, "hold-test") }, {}) }
            await {
                SyncJournalStore(directory.resolve("vault-state").toPath(), key).use { it.status().scope == null }
            }
            assertFalse(callbackOffMain.get())
        } finally {
            main { controller.close() }
            runBlocking { withTimeout(15_000) { parent.children.toList().joinAll() } }
            parent.cancel()
            key.fill(0)
            check(directory.parentFile.canonicalFile == context.cacheDir.canonicalFile && directory.name.startsWith("sync-hold-"))
            directory.deleteRecursively()
        }
    }
}
