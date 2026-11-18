package com.xallor.app

import android.app.KeyguardManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** Dedicated emulator with test PIN 123456 configured by the runner. No mocked authentication. */
@RunWith(AndroidJUnit4::class)
class SystemCredentialFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val evidence get() = context.testEvidenceDirectory()
    private val checkpoints = mutableListOf<String>()
    private var successfulAuthentications = 0
    private val documentsSelector get() = By.pkg(Pattern.compile("com\\.(?:google\\.)?android\\.documentsui"))
    private fun checkpoint(name: String, passed: Boolean = false) {
        checkpoints += name
        evidence.resolve("credential-flow.json").writeText(JSONObject()
            .put("passed", passed).put("api", android.os.Build.VERSION.SDK_INT)
            .put("checkpoints", org.json.JSONArray(checkpoints))
            .put("successfulSystemAuthentications", successfulAuthentications)
            .put("applicationLockTested", true).toString(2))
    }

    companion object {
        @BeforeClass @JvmStatic fun resetFixture() {
            BackupFlowTest.resetDedicatedDebugFixture()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.getSystemService(KeyguardManager::class.java).isDeviceSecure) { "Dedicated emulator test PIN must be configured" }
            check(context.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", true).commit())
        }
    }

    private fun waitText(text: String) {
        try { rule.waitUntil(20000) { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() } }
        catch (error: Throwable) {
            device.dumpWindowHierarchy(evidence.resolve("credential-failure.xml"))
            throw error
        }
    }
    private val pinSelector get() = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    private fun pinInput(): androidx.test.uiautomator.UiObject2 {
        val entry = device.wait(Until.findObject(pinSelector), 15000)
        if (entry == null) device.dumpWindowHierarchy(evidence.resolve("credential-window.xml"))
        assertNotNull("System PIN input missing; see credential-window.xml", entry)
        val state = device.executeShellCommand("dumpsys activity activities").lineSequence()
            .filter { it.contains("topResumedActivity") }.joinToString("\n")
        evidence.resolve("credential-activity.txt").writeText(state)
        return entry!!
    }
    private fun cancelPin() {
        pinInput()
        device.pressBack()
        if (!device.wait(Until.gone(pinSelector), 1500)) device.pressBack() // First Back can dismiss the IME.
        assertTrue(device.wait(Until.gone(pinSelector), 10000))
    }
    private fun enterPin(documents: Boolean = false) {
        pinInput().text = "123456"
        device.pressEnter()
        assertTrue(device.wait(Until.gone(pinSelector), 15000))
        val destination = if (documents) documentsSelector else By.pkg(context.packageName)
        val arrived=device.wait(Until.hasObject(destination), 20000)
        if(!arrived) device.dumpWindowHierarchy(evidence.resolve("after-pin-window.xml"))
        assertTrue("Expected destination after system authentication",arrived)
        successfulAuthentications++
    }
    private fun returnFromHome() {
        device.pressHome()
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test fun realCredentialLockCancelExportAndDisable() {
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("手动输入").performClick()
        enterPin()
        try {
            rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("服务名称").fetchSemanticsNodes().isNotEmpty() }
        } catch (error: Throwable) {
            device.dumpWindowHierarchy(evidence.resolve("after-credential.xml"))
            throw error
        }
        rule.onNodeWithContentDescription("服务名称").performTextInput("GitHub")
        rule.onNodeWithContentDescription("账号名称").performTextInput("auth-user")
        rule.onNodeWithContentDescription("密钥").performTextInput("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.awaitHomeToken("auth-user")
        val vault = context.noBackupFilesDir.resolve("vault-state/state.bin")
        val wrapper = context.noBackupFilesDir.resolve("key-envelope.json")
        val before = vault.readBytes()
        assertTrue(JSONObject(wrapper.readText()).getBoolean("locked"))
        checkpoint("createdProtectedVault")

        returnFromHome()
        cancelPin() // Automatically asks on entry, without tapping a custom unlock page.
        waitText("解锁已取消或不可用")
        rule.onNodeWithText("知道了").performClick()
        rule.onNodeWithText("auth-user").assertDoesNotExist()
        rule.onNodeWithText("解锁").assertExists()
        assertArrayEquals(before, vault.readBytes())
        checkpoint("cancelPreservesCiphertext")
        rule.onNodeWithText("解锁").performClick()
        enterPin()
        rule.awaitHomeToken("auth-user")

        returnFromHome()
        pinInput()
        returnFromHome() // Leaving during an outstanding prompt must invalidate that operation.
        enterPin()
        rule.awaitHomeToken("auth-user")
        assertArrayEquals(before, vault.readBytes())
        checkpoint("leaveDuringPrompt")

        // A native permission dialog must not clear a protected, partially scanned batch.
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("从 Google Authenticator 迁入").performClick()
        rule.onNodeWithText("开始扫描").performClick()
        val model = ViewModelProvider(rule.activity)[VaultViewModel::class.java]
        val scanTurn = model.state.value.importGeneration
        rule.runOnIdle { model.acceptScan(MigrationFixtures.page(0), scanTurn) }
        waitText("已读取 1 / 2 张")
        rule.onNodeWithText("允许相机访问").performClick()
        SystemPermissionUi.choose("permission_deny_button")
        waitText("已读取 1 / 2 张")
        rule.onNodeWithText("允许相机访问").performClick()
        SystemPermissionUi.choose("permission_allow_foreground_only_button")
        rule.waitUntil(30000) { rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在取景")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.onNodeWithText("已读取 1 / 2 张").assertExists()
        assertFalse(model.state.value.locked)
        checkpoint("permissionPreservesPendingImport")
        returnFromHome(); enterPin()
        rule.awaitHomeToken("auth-user")
        rule.runOnIdle {
            assertEquals(0, model.state.value.importReceived)
            assertTrue(model.state.value.importGeneration > scanTurn)
            model.acceptScan(MigrationFixtures.page(1), scanTurn)
            assertNull(model.state.value.importRows)
        }
        assertArrayEquals(before, vault.readBytes())
        checkpoint("homeClearsPendingImport")

        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("导出加密备份").performClick()
        fun fillPassword() {
            rule.onNodeWithContentDescription("备份密码").performTextInput("public-auth-backup-123")
            rule.onNodeWithContentDescription("确认密码").performTextInput("public-auth-backup-123")
            rule.onNodeWithText("选择保存位置").performClick()
        }
        fillPassword()
        cancelPin()
        waitText("导出验证已取消，未创建备份")
        assertArrayEquals(before, vault.readBytes())
        checkpoint("cancelExport")
        rule.onNodeWithText("知道了").performClick()
        fillPassword(); enterPin(documents = true)
        assertTrue(device.wait(Until.hasObject(documentsSelector), 20000))
        device.pressBack() // Cancel the destination; returning to the app must authenticate again.
        if (!device.wait(Until.gone(documentsSelector), 1500)) device.pressBack()
        enterPin()
        rule.awaitHomeToken("auth-user")
        checkpoint("returnFromDocumentsRequiresAuthentication")

        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithContentDescription("应用锁").performScrollTo().performClick()
        enterPin()
        rule.waitUntil(20000) { !JSONObject(wrapper.readText()).getBoolean("locked") }
        rule.onNodeWithContentDescription("应用锁").assertIsOff()
        assertArrayEquals(before, vault.readBytes())
        rule.onNodeWithText("令牌", useUnmergedTree = true).performClick()
        returnFromHome()
        rule.awaitHomeToken("auth-user")
        assertFalse(device.hasObject(By.pkg("com.android.settings")))
        assertFalse(device.hasObject(pinSelector))
        assertTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        checkpoint("disabledLockRewrappedSameVault", passed = true)
    }
}
