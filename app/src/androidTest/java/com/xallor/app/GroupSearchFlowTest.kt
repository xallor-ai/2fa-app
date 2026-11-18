package com.xallor.app

import android.view.WindowManager
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import org.json.JSONArray
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.OtpAlgorithm
import com.xallor.otp.Totp
import com.xallor.vault.*
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real encrypted storage and installed UI; grouping never changes OTP identity or parameters. */
@RunWith(AndroidJUnit4::class)
class GroupSearchFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    companion object {
        @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture()
    }

    private fun visible(text: String) = rule.waitUntil(15000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun groupSaved(name: String) = rule.waitUntil(15000) {
        rule.onAllNodesWithContentDescription("编辑分组 $name").fetchSemanticsNodes().isNotEmpty()
    }
    private fun back() = rule.onNodeWithContentDescription("返回").performClick()
    private fun search(text: String) = rule.onNodeWithContentDescription("搜索账号").performTextReplacement(text)
    private fun createGroup(name: String) {
        rule.onNodeWithContentDescription("新增分组").performClick()
        rule.onNodeWithContentDescription("分组名称").performTextInput(name)
        rule.onNodeWithText("保存分组").performClick()
        groupSaved(name)
    }
    private fun readVault(): VaultDocument {
        var key: ByteArray? = null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host, false) { key = it.getOrThrow() } }
        val owned = checkNotNull(key)
        try {
            return JournalTestFiles.read(context, owned)
        } finally { owned.fill(0) }
    }
    private fun capture(name: String) {
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try {
            val file = context.testEvidenceDirectory().resolve(name)
            captureVisibleScreenshot(device,file)
        } finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }

    private fun saveDetail() {
        try {
            rule.editDetailAccountAndSave("work.alias", "groups")
            rule.awaitHomeToken("work.alias")
        } catch (failure: Throwable) {
            // Observe only after failure. No retry, focus clearing, keyboard hiding,
            // extra navigation or production state mutation can turn this into a pass.
            runCatching {
                val samples=JSONArray()
                repeat(2) { index ->
                    val sample=JSONObject().put("elapsedMillis",SystemClock.elapsedRealtime())
                    rule.activityRule.scenario.onActivity { host ->
                        val view=host.window.decorView
                        val insets=ViewCompat.getRootWindowInsets(view)
                        sample.put("decorWidth",view.width).put("decorHeight",view.height)
                            .put("imeVisible",insets?.isVisible(WindowInsetsCompat.Type.ime()))
                            .put("imeBottom",insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom)
                        val rect=android.graphics.Rect();view.getWindowVisibleDisplayFrame(rect)
                        sample.put("visibleFrame",rect.toShortString())
                    }
                    val save=rule.onNodeWithText("保存更改").fetchSemanticsNode()
                    sample.put("buttonInWindow",save.boundsInWindow.toString())
                        .put("buttonInRoot",save.boundsInRoot.toString())
                        .put("buttonSize",save.size.toString())
                    samples.put(sample)
                    context.testEvidenceDirectory().resolve("group-save-$index-semantics.txt")
                        .writeText(rule.onRoot(useUnmergedTree=true).printToString())
                    capture("group-save-$index.png")
                    if(index==0) SystemClock.sleep(500)
                }
                context.testEvidenceDirectory().resolve("group-save-failure.json")
                    .writeText(JSONObject().put("failure",failure.toString()).put("samples",samples).toString(2))
            }.exceptionOrNull()?.let { failure.addSuppressed(it) }
            throw failure
        }
    }

    @Test fun renameValidateDeletePreserveTokensAndSearch() {
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("粘贴 URI").performClick()
        rule.onNodeWithContentDescription("otpauth URI").performTextInput("otpauth://totp/GitHub:original-group-user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=GitHub&algorithm=SHA256&digits=8&period=60")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.awaitHomeToken("original-group-user")
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("手动输入").performClick()
        rule.onNodeWithContentDescription("服务名称").performTextInput("Dropbox")
        rule.onNodeWithContentDescription("账号名称").performTextInput("other-user")
        rule.onNodeWithContentDescription("密钥").performTextInput("JBSWY3DPEHPK3PXP")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.awaitHomeToken("other-user")
        rule.onNodeWithContentDescription("管理分组").performClick()
        createGroup("Work"); createGroup("Personal")
        val vault = context.noBackupFilesDir.resolve("vault-state/state.bin")
        val unchanged = vault.readBytes()
        rule.onNodeWithContentDescription("编辑分组 Personal").performClick()
        rule.onNodeWithContentDescription("分组名称").performTextReplacement("work")
        rule.onNodeWithText("保存分组").performClick()
        rule.onNodeWithText("分组已存在").assertExists()
        assertArrayEquals(unchanged, vault.readBytes())
        rule.onNodeWithContentDescription("分组名称").performTextReplacement("未分组")
        rule.onNodeWithText("保存分组").performClick()
        rule.onNodeWithText("全部和未分组是系统分组，不能使用此名称").assertExists()
        assertArrayEquals(unchanged, vault.readBytes())
        rule.onNodeWithContentDescription("分组名称").performTextReplacement("Private")
        rule.onNodeWithText("保存分组").performClick()
        groupSaved("Private"); back()

        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithText("未分组").performClick()
        rule.onNodeWithText("Work").performClick()
        saveDetail()
        search("gitlhub")
        rule.onNodeWithText("work.alias").assertExists()
        rule.onNodeWithText("含近似匹配").assertExists()
        rule.onNodeWithText("Dropbox").assertDoesNotExist()
        search("ORIGINAL-GROUP-USER")
        rule.onNodeWithText("work.alias").assertExists()
        search("WORK.ALIAS")
        rule.onNodeWithText("work.alias").assertExists()
        search("")
        rule.onNodeWithText("Work").performClick()
        rule.onNodeWithText("Dropbox").assertDoesNotExist()
        rule.onNodeWithContentDescription("管理分组").performClick()
        rule.onNodeWithContentDescription("编辑分组 Work").performClick()
        rule.onNodeWithContentDescription("分组名称").performTextReplacement("Team")
        rule.onNodeWithText("保存分组").performClick()
        groupSaved("Team")
        capture("groups.png")
        back()
        rule.onNodeWithText("Team").assertIsSelected()
        rule.onNodeWithText("Dropbox").assertDoesNotExist()
        rule.activityRule.scenario.recreate()
        rule.awaitHomeToken("work.alias")
        rule.onNodeWithText("Team").assertExists()
        val before = readVault()
        try {
            val token = before.entries.single { it.issuer == "GitHub" }
            assertEquals(OtpAlgorithm.SHA256, token.parameters.algorithm)
            assertEquals(8, token.parameters.digits)
            assertEquals(60, token.parameters.periodSeconds)
            rule.onNodeWithText("Team").performClick()
            rule.onNodeWithContentDescription("管理分组").performClick()
            rule.onNodeWithContentDescription("编辑分组 Team").performClick()
            rule.onNodeWithText("删除分组").performClick()
            rule.onNodeWithText("其中 1 个令牌将移入未分组，验证码会保留。").assertExists()
            capture("group-delete.png")
            val cancelled = vault.readBytes()
            rule.onNodeWithText("取消").performClick()
            assertArrayEquals(cancelled, vault.readBytes())
            rule.onNodeWithText("删除分组").performClick()
            rule.onNodeWithText("删除分组，保留账号").performClick()
            visible("Private"); back()
            rule.onNodeWithText("Team").assertDoesNotExist()
            rule.onNodeWithText("全部").assertIsSelected()
            rule.onNodeWithText("work.alias").assertExists()
            rule.onNodeWithText("other-user").assertExists()
            readVault().use { after ->
                assertEquals(2, after.entries.size)
                assertEquals(listOf("Private"), after.groups.map { it.name })
                for (old in before.entries) {
                    val current = after.entries.single { it.id == old.id }
                    assertEquals(old.accountLabel, current.accountLabel)
                    assertEquals(old.accountAlias, current.accountAlias)
                    assertEquals(old.parameters, current.parameters)
                    assertEquals(old.iconId, current.iconId)
                    assertNull(current.groupId)
                    assertEquals(Totp.generate(old.secret, old.parameters, 123456), Totp.generate(current.secret, current.parameters, 123456))
                }
            }
        } finally { before.close() }
        rule.onNodeWithText("未分组").performClick()
        rule.onNodeWithText("other-user").assertExists()
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("分组管理").performClick()
        back()
        rule.onNodeWithText("导出加密备份").assertExists()
    }
}
