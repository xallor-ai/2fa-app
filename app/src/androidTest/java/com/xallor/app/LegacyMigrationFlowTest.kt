package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LegacyMigrationFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object { @BeforeClass @JvmStatic fun reset() = BackupFlowTest.resetDedicatedDebugFixture() }
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun visible(text: String) = rule.waitUntil(15000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun oldKeystoreVaultMigratesThroughRealViewModelAndRemainsEditable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var obtained: ByteArray? = null
        rule.activityRule.scenario.onActivity { activity -> DeviceVaultKey(activity).open(activity, false) { obtained = it.getOrThrow() } }
        val key = checkNotNull(obtained)
        try {
            VaultDocument(listOf(TokenEntry("GitHub", "migration-original", SecretBytes(ByteArray(20) { 7 }),
                OtpParameters(OtpAlgorithm.SHA256, 8, 60), id(1), "migration-alias", id(2), "github")),
                listOf(TokenGroup(id(2), "Work")), buildJsonObject { put("future-extension", true) },
                listOf(TokenDeletion(id(3), id(4), 100))).use { original ->
                val expected = VaultCodec.encode(original)
                EncryptedFileStore(context.noBackupFilesDir.resolve("vault.bin").toPath(), key, "xallor:local:v1").use { it.update { expected.copyOf() } }
                assertFalse(context.noBackupFilesDir.resolve("vault-state/state.bin").exists())
                rule.activityRule.scenario.onActivity { activity -> ViewModelProvider(activity)[VaultViewModel::class.java].unlock(activity) }
                visible("migration-alias")
                assertFalse(context.noBackupFilesDir.resolve("vault.bin").exists())
                JournalTestFiles.read(context, key).use { assertArrayEquals(expected, VaultCodec.encode(it)) }
                rule.onNodeWithText("GitHub").performClick()
                rule.editDetailAccountAndSave("migration-edited", "legacy")
                // The editable draft already contains this string before the save.
                // Require the actual home list before probing persisted bytes.
                rule.awaitHomeToken("migration-edited")
                // A leftover old-format copy cannot roll the edited journal back on the next unlock.
                EncryptedFileStore(context.noBackupFilesDir.resolve("vault.bin").toPath(), key, "xallor:local:v1").use { it.update { expected.copyOf() } }
                LocalVaultRepository(context.noBackupFilesDir.toPath(), key).use { repository ->
                    repository.initialize()
                    repository.readLocal().use { current ->
                        assertEquals("migration-edited", current.entries.single().displayAccount)
                        assertEquals(OtpParameters(OtpAlgorithm.SHA256, 8, 60), current.entries.single().parameters)
                        assertEquals(original.deletions, current.deletions)
                        assertEquals(original.extensions, current.extensions)
                    }
                }
                rule.activityRule.scenario.recreate()
                rule.awaitHomeToken("migration-edited")
                assertFalse(JournalTestFiles.ciphertext(context).contains("migration-original"))
                assertFalse(context.noBackupFilesDir.resolve("vault.bin").exists())
                expected.fill(0)
            }
        } finally { key.fill(0) }
    }
}
