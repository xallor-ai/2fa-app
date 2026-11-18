package com.xallor.app

import android.app.KeyguardManager
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.app.security.DeviceScreenLockRequiredException
import com.xallor.app.security.DeviceVaultKey
import com.xallor.backup.BackupService
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.VaultDocument
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** No system credential, actual encrypted old vault with its wrapper missing. No mocked Keyguard. */
@RunWith(AndroidJUnit4::class)
class KeyRecoveryPrerequisiteTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    companion object {
        @BeforeClass @JvmStatic fun configure() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug")
            if (InstrumentationRegistry.getArguments().getString("setupPinReturn") == "true") {
                check(InstrumentationRegistry.getArguments().getString("publicPinSetupFixture") == "fresh-reset")
                check(BuildConfig.DEBUG && BuildConfig.ACCOUNT_ORIGIN.isEmpty())
                check(context.noBackupFilesDir.listFiles().orEmpty().isEmpty())
            }
            check(!context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            check(!context.noBackupFilesDir.resolve("vault-state").exists())
            check(!context.noBackupFilesDir.resolve("key-envelope.json").exists())
            check(context.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", true).commit())
            val key = ByteArray(32) { 23 } // Public fixture. Its absent wrapper represents unrecoverable local protection.
            try {
                LocalVaultRepository(context.noBackupFilesDir.toPath(), key).use { vault ->
                    vault.initialize()
                    vault.updateLocal { VaultDocument(listOf(TokenEntry("GitHub", "preserved-old-vault", SecretBytes(ByteArray(20) { 7 })))) }
                }
            } finally { key.fill(0) }
        }
    }

    private fun visible(text: String) = rule.waitUntil(20000) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun tap(text: String) { visible(text); rule.onNode(hasText(text) and hasClickAction()).assertIsDisplayed().performClick() }

    @Test fun missingScreenLockBlocksBeforeAllocationAndOffersRealSystemSettings() {
        val home = context.noBackupFilesDir
        val original = home.resolve("vault-state/state.bin").readBytes()
        fun unchanged() {
            assertArrayEquals(original, home.resolve("vault-state/state.bin").readBytes())
            assertFalse(home.resolve("active-vault").exists())
            assertFalse(home.resolve("vault-generations").exists())
            assertFalse(home.resolve("key-envelope.json").exists())
            assertTrue(context.getSharedPreferences("preferences", 0).getBoolean("app_lock", false))
        }
        visible("设备密钥不可用，请从备份恢复"); tap("知道了"); tap("从备份恢复")
        visible("先设置手机锁屏")
        rule.onNodeWithText("选择备份文件").assertDoesNotExist()
        rule.onNodeWithText("恢复所选令牌").assertDoesNotExist()
        lateinit var model: VaultViewModel
        rule.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VaultViewModel::class.java] }

        // A late/programmatic confirmation must also stop before allocation, even with decrypted rows.
        val backup = context.cacheDir.resolve("screen-lock-recovery.xallor")
        val password = "screen-lock-recovery-public-123"
        VaultDocument(listOf(TokenEntry("GitHub", "replacement", SecretBytes(ByteArray(20) { 9 })))).use { source ->
            val bytes = BackupService.export(source, password.toCharArray())
            try { backup.writeBytes(bytes) } finally { bytes.fill(0) }
        }
        try {
            rule.activityRule.scenario.onActivity { model.selectRestore(Uri.fromFile(backup)) }
            rule.waitUntil(20000) { model.state.value.restoreFileSelected }
            rule.activityRule.scenario.onActivity { model.decryptRestore(password.toCharArray()) }
            rule.waitUntil(20000) { model.state.value.restoreRows != null }
            rule.activityRule.scenario.onActivity { activity ->
                model.recoverDeviceKey(activity, model.state.value.restoreRows!!.map { it.id }.toSet()) { fail("Must not commit without screen lock") }
                assertTrue(model.state.value.recoveryNeedsScreenLock)
                assertFalse(model.state.value.busy); assertFalse(model.recoveryCommitted)
                // The platform wrapper independently enforces the prerequisite if OS state changes later.
                val directory = context.cacheDir.resolve("screen-lock-wrapper").apply { check(mkdirs()) }
                val key = ByteArray(32) { 5 }
                var answered = false
                try {
                    DeviceVaultKey(context, directory).protectReplacement(activity, key, true) { result ->
                        answered = true
                        assertTrue(result.exceptionOrNull() is DeviceScreenLockRequiredException)
                    }
                    assertTrue(answered); assertTrue(directory.listFiles()!!.isEmpty())
                    assertArrayEquals(ByteArray(32) { 5 }, key)
                } finally { key.fill(0); assertTrue(directory.delete()) }
            }
            unchanged()
            tap("设置手机锁屏")
            assertTrue("Actual Android security settings must open", device.wait(Until.hasObject(By.pkg("com.android.settings")), 15000))
            if (InstrumentationRegistry.getArguments().getString("setupPinReturn") == "true") {
                KeyRecoveryPinSetupScenario(rule).run(model, backup, ::unchanged)
                return
            }
            device.pressBack(); visible("先设置手机锁屏")
            rule.activityRule.scenario.onActivity {
                assertTrue(model.state.value.appLock); assertTrue(model.state.value.recoveryNeedsScreenLock)
                assertNull(model.state.value.restoreRows)
            }
            rule.onNodeWithText("备份密码").assertDoesNotExist()
            unchanged()
            context.testEvidenceDirectory().resolve("key-recovery-prerequisite.json").writeText(JSONObject()
                .put("passed", true).put("systemSecure", false).put("realSecuritySettingsOpened", true)
                .put("oldCiphertextPreserved", true).put("noGenerationAllocated", true)
                .put("lateConfirmBlocked", true).put("wrapperIndependentlyRejected", true)
                .put("appLockPreserved", true).put("settingsReturnClearedPreview", true).toString())
        } finally { backup.delete() }
    }
}
