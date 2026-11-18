package com.xallor.app

import android.app.KeyguardManager
import android.content.ContentValues
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.backup.BackupService
import com.xallor.sync.LocalVaultRepository
import com.xallor.sync.VaultLocations
import com.xallor.vault.VaultCodec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.regex.Pattern

/** Called only after the real no-credential prerequisite flow opened Settings. */
internal class KeyRecoveryPinSetupScenario(
    private val rule: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>
) {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private var pins = 0
    private fun visible(text: String) = rule.waitUntil(20000) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun tap(text: String) { visible(text); rule.onNode(hasText(text) and hasClickAction()).performClick() }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun currentActivity(): MainActivity {
        var activity: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
        }
        return checkNotNull(activity)
    }
    private fun pin() {
        val selector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
        val field = device.wait(Until.findObject(selector), 20000)
        assertNotNull("Expected real system authentication", field)
        field!!.text = "123456"; device.pressEnter(); pins++
        val deadline = android.os.SystemClock.elapsedRealtime() + 20000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try { if (device.findObject(selector)?.text.isNullOrEmpty()) return }
            catch (_: androidx.test.uiautomator.StaleObjectException) { return }
            Thread.sleep(100)
        }
        fail("System authentication did not finish")
    }
    private fun settingsTap(text: String) {
        val node = device.wait(Until.findObject(By.pkg("com.android.settings").text(Pattern.compile(text, Pattern.CASE_INSENSITIVE))), 15000)
        assertNotNull("Android Settings control missing: $text", node); node!!.click()
    }

    fun run(originalModel: VaultViewModel, backup: File, unchanged: () -> Unit) {
        val originalActivity = rule.activity
        val home = context.noBackupFilesDir
        val originalCipher = home.resolve("vault-state").walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(home).path to sha(it.readBytes()) }
        val proof = JSONObject().put("proofVersion", 1).put("passed", false).put("pid", android.os.Process.myPid())
        var phase = "settings-pin"
        var uri: android.net.Uri? = null
        try {
            assertFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            proof.put("emptyOriginalSystemCredential", true)
            settingsTap("Screen lock")
            settingsTap("PIN")
            val editor = By.pkg("com.android.settings").clazz("android.widget.EditText")
            val first = device.wait(Until.findObject(editor), 15000)
            assertNotNull("PIN setup editor missing", first); first!!.text = "123456"
            settingsTap("Next|Continue")
            val confirmDeadline = android.os.SystemClock.elapsedRealtime() + 15000
            while (android.os.SystemClock.elapsedRealtime() < confirmDeadline &&
                device.findObject(editor)?.text?.isEmpty() != true) Thread.sleep(100)
            val confirm = device.findObject(editor)
            assertNotNull("PIN confirmation editor missing", confirm); confirm!!.text = "123456"
            settingsTap("Confirm")
            // API30 finishes setup with a lock-screen notification choice.
            settingsTap("Done")
            assertTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            proof.put("pinCreatedThroughSettings", true)
            phase = "settings-return"
            var backs = 0
            while (!device.hasObject(By.pkg(context.packageName)) && backs < 8) {
                device.pressBack(); device.waitForIdle(); backs++
            }
            visible("重新选择文件")
            rule.activityRule.scenario.onActivity {
                assertSame(originalActivity, it)
                assertSame(originalModel, ViewModelProvider(it)[VaultViewModel::class.java])
                assertTrue(originalModel.state.value.recoveringKey)
                assertTrue(originalModel.state.value.appLock)
                assertFalse(originalModel.state.value.recoveryNeedsScreenLock)
                assertNull(originalModel.state.value.restoreRows)
            }
            rule.onNodeWithText("先设置手机锁屏").assertDoesNotExist()
            unchanged()
            proof.put("sameRecoveryActivity", true).put("realKeyguardRechecked", true)
                .put("previewClearedOnSettings", true).put("noAllocationBeforeConfirm", true)
            phase = "real-picker"
            val name = "xallor-pin-setup-${UUID.randomUUID()}.xallor"
            uri = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { it.write(backup.readBytes()) }
            assertEquals(1, context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null))
            tap("重新选择文件")
            assertTrue(device.wait(Until.hasObject(By.pkg(Pattern.compile("com\\.(?:google\\.)?android\\.documentsui"))), 15000))
            var file = device.wait(Until.findObject(By.text(name)), 10000)
            if (file == null) {
                device.findObject(By.desc("Show roots"))?.click()
                device.wait(Until.findObject(By.text("Downloads")), 5000)?.click()
                file = device.wait(Until.findObject(By.text(name)), 10000)
            }
            assertNotNull("Recovery fixture missing in DocumentsUI", file); file!!.click()
            visible("查看备份")
            rule.onNodeWithContentDescription("备份密码").performTextInput("screen-lock-recovery-public-123")
            tap("查看备份"); visible("可恢复 1 · 已存在 0")
            phase = "protected-replacement"
            tap("恢复所选令牌"); pin(); pin(); pin()
            rule.awaitHomeToken("replacement")
            rule.onNodeWithText("preserved-old-vault").assertDoesNotExist()
            val selected = VaultLocations(home.toPath()).current().directory
            assertNotEquals(home.toPath(), selected)
            var key: ByteArray? = null
            val host = currentActivity()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val model = ViewModelProvider(host)[VaultViewModel::class.java]
                assertTrue(model.state.value.appLock); assertFalse(model.state.value.locked)
                assertNull(model.accounts.state.value.info)
                model.keyProtection.open(host, true) { key = it.getOrThrow() }
            }
            phase = "persisted-content"; pin(); rule.waitUntil(15000) { key != null }
            val owned = checkNotNull(key)
            val expected = BackupService.decrypt(backup.readBytes(), "screen-lock-recovery-public-123".toCharArray()).use(VaultCodec::encode)
            try {
                val actual = LocalVaultRepository(selected, owned).use { vault -> vault.initialize(); vault.readLocal().use(VaultCodec::encode) }
                try { assertArrayEquals(expected, actual) } finally { actual.fill(0) }
                proof.put("expectedCanonicalSha256", sha(expected))
            } finally { owned.fill(0); expected.fill(0) }
            originalCipher.forEach { (name, hash) -> assertEquals(hash, sha(home.resolve(name).readBytes())) }
            assertFalse(home.resolve("key-envelope.json").exists())
            proof.put("oldCiphertext", JSONObject(originalCipher)).put("oldCiphertextPreserved", true)
                .put("appLockPreserved", true).put("systemPicker", true).put("newProtectionAuthenticated", true)
                .put("newActivityReadSelectedVault", true).put("fullCanonicalVerified", true).put("passed", true)
        } catch (failure: Throwable) {
            context.testEvidenceDirectory().resolve("key-recovery-pin-setup-window.xml").let(device::dumpWindowHierarchy)
            throw failure
        } finally {
            proof.put("phase", phase).put("systemPins", pins)
            val removed = uri?.let { context.contentResolver.delete(it, null, null) == 1 } ?: true
            proof.put("fixtureDocumentRemoved", removed)
            context.testEvidenceDirectory().resolve("key-recovery-pin-setup.json").writeText(proof.toString(2))
            assertTrue("Owned recovery document must be removed", removed)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class KeyRecoveryPinSetupResumeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun newProcessUsesTheNewSystemPinAndReadsFullSelectedVault() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = JSONObject(context.testEvidenceDirectory().resolve("key-recovery-pin-setup.json").readText())
        assertTrue(previous.getBoolean("passed")); assertNotEquals(previous.getInt("pid"), android.os.Process.myPid())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
        fun pin() {
            val field = device.wait(Until.findObject(selector), 20000)
            assertNotNull(field); field!!.text = "123456"; device.pressEnter()
            assertTrue(device.wait(Until.gone(selector), 20000))
        }
        pin(); rule.awaitHomeToken("replacement")
        var key: ByteArray? = null
        rule.activityRule.scenario.onActivity { host ->
            val model = ViewModelProvider(host)[VaultViewModel::class.java]
            assertTrue(model.state.value.appLock); assertFalse(model.state.value.locked)
            model.keyProtection.open(host, true) { key = it.getOrThrow() }
        }
        pin(); rule.waitUntil(15000) { key != null }
        val owned = checkNotNull(key)
        val selected = VaultLocations(context.noBackupFilesDir.toPath()).current().directory
        assertNotEquals(context.noBackupFilesDir.toPath(), selected)
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        try {
            val actual = LocalVaultRepository(selected, owned).use { vault -> vault.initialize(); vault.readLocal().use(VaultCodec::encode) }
            try { assertEquals(previous.getString("expectedCanonicalSha256"), sha(actual)) } finally { actual.fill(0) }
        } finally { owned.fill(0) }
        val old = previous.getJSONObject("oldCiphertext")
        old.keys().forEach { name -> assertEquals(old.getString(name), sha(context.noBackupFilesDir.resolve(name).readBytes())) }
        context.testEvidenceDirectory().resolve("key-recovery-pin-setup-resume.json").writeText(JSONObject()
            .put("passed", true).put("systemPins", 2).put("pid", android.os.Process.myPid()).put("previousPid", previous.getInt("pid"))
            .put("fullCanonicalVerified", true).put("oldCiphertextPreserved", true).toString())
    }
}
