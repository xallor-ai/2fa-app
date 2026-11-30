package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID
import org.json.JSONObject
import android.view.WindowManager
import android.graphics.BitmapFactory
import com.xallor.app.security.DeviceVaultKey
import com.xallor.vault.EncryptedFileStore
import com.xallor.vault.VaultCodec

/** Real system DocumentsUI export/import, password validation and local merge. Public fixture only. */
@RunWith(AndroidJUnit4::class)
class BackupFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val password = "public-backup-password-123"
    private val filename = "xallor-device-test-${UUID.randomUUID()}.xallor"
    private val homeClicks by lazy { PhysicalClickReadiness(rule, "physical-click-backup-home.json") }

    companion object {
        @JvmStatic @BeforeClass fun resetDedicatedDebugFixture() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug")
            JournalTestFiles.resetDedicatedDebug(context)
            val wrapper = context.noBackupFilesDir.resolve("key-envelope.json")
            if (wrapper.exists()) {
                val alias = JSONObject(wrapper.readText()).getString("alias")
                check(alias.matches(Regex("xallor-vault-[0-9a-f-]{36}")))
                KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            }
            listOf("key-envelope.json", "key-envelope.json.bak", "vault.bin", "vault.bin.lock").forEach {
                val file = context.noBackupFilesDir.resolve(it)
                check(!file.exists() || file.delete())
            }
            check(context.getSharedPreferences("preferences", 0).edit().clear().putBoolean("app_lock", false).commit())
        }
    }

    private fun visible(text: String, timeout: Long = 20000) = rule.waitUntil(timeout) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun home(expectedAccount: String?) {
        var navigationClickAttempts = 0
        try {
            navigationClickAttempts++
            homeClicks.click(rule.onNodeWithText("令牌", useUnmergedTree = true),
                scrollOnce = false, imePhase = PhysicalClickReadiness.ImePhase.HIDDEN)
            if (expectedAccount != null) rule.awaitHomeToken(expectedAccount)
            else rule.waitUntil(20000) {
                rule.onAllNodesWithContentDescription("搜索账号").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() &&
                    rule.onAllNodesWithText("暂无令牌").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
            }
        } catch (failure: Throwable) {
            val report = JSONObject().put("expectedAccount", expectedAccount ?: JSONObject.NULL)
                .put("expectedEmpty", expectedAccount == null).put("navigationClickAttempts", navigationClickAttempts)
                .put("failureType", failure.javaClass.name).put("editableTextRecorded", false)
            runCatching {
                report.put("rootCount", rule.onAllNodes(isRoot(), useUnmergedTree=true).fetchSemanticsNodes().size)
                    .put("homeSearchPresent", rule.onAllNodesWithContentDescription("搜索账号").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty())
                val labels = JSONObject()
                listOf("导出加密备份", "从备份恢复", "暂无令牌", "备份已保存", "完成", "查看备份", "GitHub", "backup-user", "backup-alias", "Work").forEach { label ->
                    labels.put(label, rule.onAllNodesWithText(label).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty())
                }
                report.put("knownScreenLabels", labels)
            }.onFailure { report.put("semanticsDiagnosticFailureType", it.javaClass.name) }
            runCatching {
                rule.activityRule.scenario.onActivity { activity ->
                    val decor = activity.window.decorView
                    val insets = ViewCompat.getRootWindowInsets(decor)
                    report.put("mainWindowFocused", decor.hasWindowFocus())
                        .put("imeVisible", insets?.isVisible(WindowInsetsCompat.Type.ime()))
                        .put("imeBottom", insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom)
                }
            }.onFailure { report.put("viewportDiagnosticFailureType", it.javaClass.name) }
            runCatching {
                InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory()
                    .resolve("backup-home-failure.json").writeText(report.toString(2))
            }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
    }
    private fun settings() = rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try {
            val file = context.testEvidenceDirectory().resolve(name)
            captureVisibleScreenshot(device,file)
        }
        finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }
    private fun selectFile() {
        rule.onNodeWithText("选择备份文件").performClick()
        val file = device.wait(Until.findObject(By.text(filename)), 15000)
        if (file == null) {
            val dump = InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory().resolve("backup-picker.xml")
            device.dumpWindowHierarchy(dump)
        }
        assertNotNull("Exported backup is absent from DocumentsUI; see backup-picker.xml", file)
        file!!.click()
        visible("查看备份")
    }
    private fun decrypt(value: String) {
        rule.onNodeWithContentDescription("备份密码").performTextInput(value)
        rule.onNodeWithText("查看备份").performClick()
    }

    private fun deletionSnapshotPurged(): Boolean {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var key: ByteArray? = null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host, false) { key = it.getOrThrow() } }
        val owned = checkNotNull(key)
        try {
            JournalTestFiles.read(context, owned).use { return it.pendingUndo == null && it.entries.isEmpty() }
        } finally { owned.fill(0) }
    }

    @Test fun encryptedFileRoundTripWrongPasswordCancelAndDuplicates() {
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("手动输入").performClick()
        rule.onNodeWithContentDescription("服务名称").performTextInput("GitHub")
        rule.onNodeWithContentDescription("账号名称").performTextInput("backup-user")
        rule.onNodeWithContentDescription("密钥").performTextInput("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        homeClicks.click(
            rule.onNodeWithText("保存令牌"), scrollOnce = true,
            imePhase = PhysicalClickReadiness.ImePhase.EDITING)
        rule.awaitHomeToken("backup-user")
        rule.onNodeWithContentDescription("管理分组").performClick()
        rule.onNodeWithContentDescription("新增分组").performClick()
        rule.onNodeWithContentDescription("分组名称").performTextInput("Work")
        rule.onNodeWithText("保存分组").performClick()
        rule.waitUntil(20000) { rule.onAllNodesWithContentDescription("编辑分组 Work").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("返回").performClick()
        home("backup-user")
        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithText("未分组").performClick()
        rule.onNodeWithText("Work").performClick()
        rule.editDetailAccountAndSave("backup-alias", "backup")
        rule.awaitHomeToken("backup-alias")
        settings()
        rule.onNodeWithText("导出加密备份").performClick()
        capture("backup-export.png")
        rule.onNodeWithContentDescription("备份密码").performTextInput(password)
        rule.onNodeWithContentDescription("确认密码").performTextInput(password)
        rule.onNodeWithText("选择保存位置").performClick()
        val pickerPackage = java.util.regex.Pattern.compile("com\\.(?:google\\.)?android\\.documentsui")
        val editor = device.wait(Until.findObject(By.pkg(pickerPackage).clazz("android.widget.EditText")), 20000)
        assertNotNull("System save dialog is missing", editor)
        editor!!.text = filename
        val save = device.wait(Until.findObject(By.text("SAVE")), 10000)
        assertNotNull("System save button is missing", save)
        save!!.click()
        visible("备份已保存", 30000)
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithContentDescription("返回").performClick()
        home("backup-alias")
        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithText("删除账号").performScrollTo().assertIsDisplayed().performClick()
        visible("暂无令牌")
        // Wait for independent, expected expiry maintenance before byte-for-byte no-write checks.
        // Wrong-password and cancelled restore must still leave this stable ciphertext unchanged.
        rule.waitUntil(15000) { deletionSnapshotPurged() }

        settings()
        rule.onNodeWithText("从备份恢复").performClick()
        selectFile()
        val vault = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir.resolve("vault-state/state.bin")
        val before = vault.readBytes()
        decrypt("wrong-password-12345")
        visible("密码错误或备份文件无效，现有令牌未改变")
        assertArrayEquals(before, vault.readBytes())
        rule.onNodeWithText("知道了").performClick()
        decrypt(password)
        visible("可恢复 1 · 已存在 0")
        rule.onNodeWithText("backup-alias").assertExists()
        rule.onNodeWithText("撤销").assertDoesNotExist()
        capture("backup-restore-preview.png")
        rule.onNodeWithContentDescription("返回").performClick()
        assertArrayEquals(before, vault.readBytes())
        home(null)
        rule.onNodeWithText("暂无令牌").assertExists()

        settings()
        rule.onNodeWithText("从备份恢复").performClick()
        selectFile(); decrypt(password)
        visible("可恢复 1 · 已存在 0")
        // The password editor has just left composition. Wait for its real IME
        // viewport to settle before the single restore tap; keep the result deadline.
        PhysicalClickReadiness(rule, "physical-click-backup-restore.json").click(
            rule.onNodeWithText("恢复所选令牌"), scrollOnce = false,
            imePhase = PhysicalClickReadiness.ImePhase.HIDDEN)
        visible("已恢复 1 个令牌")
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithText("backup-alias").assertExists()
        rule.onNodeWithText("Work").assertExists()
        settings()
        rule.onNodeWithText("从备份恢复").performClick()
        selectFile(); decrypt(password)
        visible("可恢复 0 · 已存在 1")
        rule.onNodeWithText("恢复所选令牌").assertIsNotEnabled()
        rule.onNodeWithContentDescription("返回").performClick()
        home("backup-alias")
    }
}
