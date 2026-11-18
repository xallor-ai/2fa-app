package com.xallor.app

import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.importer.OtpUri
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrandFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object { @JvmStatic @BeforeClass fun fixture()=BackupFlowTest.resetDedicatedDebugFixture() }
    private fun model()=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
    private fun choice(value: String) {
        rule.onNodeWithContentDescription("图标").performScrollTo().performClick()
        rule.onNode(hasText(value) and hasClickAction()).performScrollTo().performClick()
    }
    private fun save() {
        rule.onNodeWithText("保存更改").performScrollTo().performClick()
        rule.waitUntil(20000) {rule.onAllNodesWithText("账号详情").fetchSemanticsNodes().isEmpty() && !model().state.value.busy}
    }
    private fun screenshot(name: String) {
        rule.waitForIdle()
        rule.activityRule.scenario.onActivity { it.window.insetsController?.hide(WindowInsets.Type.ime()); it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try { captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
            InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory().resolve(name)) }
        finally { rule.activityRule.scenario.onActivity {it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)} }
    }
    @Test fun manualChoiceEditCancelAutoLetterAndEncryptedReopen() {
        rule.waitUntil(20000) {!model().state.value.locked && !model().state.value.busy}
        rule.onNodeWithContentDescription("添加令牌").performClick();rule.onNodeWithText("手动输入").performClick()
        for ((label,value) in listOf("服务名称" to "GitHub", "账号名称" to "brand-user", "密钥" to "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")) {
            rule.onNodeWithContentDescription(label).performScrollTo().performTextInput(value)
        }
        choice("Google")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.awaitHomeToken("brand-user")
        val id=model().state.value.tokens.single().id
        assertEquals("google",model().state.value.tokens.single().iconId)
        rule.onNodeWithText("brand-user").performClick();choice("字母图标");save()
        assertEquals("letter",model().state.value.tokens.single().iconId)
        rule.onNodeWithText("brand-user").performClick();choice("自动识别");save()
        assertNull(model().state.value.tokens.single().iconId)
        rule.onNodeWithText("brand-user").performClick();choice("Slack")
        rule.onNodeWithContentDescription("返回").performClick()
        assertNull(model().state.value.tokens.single().iconId) // unsaved choice cannot mutate vault.
        rule.onNodeWithText("brand-user").performClick();choice("Figma")
        rule.onNodeWithContentDescription("服务名称").performScrollTo().performTextReplacement("GitLab")
        screenshot("brand-detail.png");save()
        rule.activityRule.scenario.recreate()
        rule.waitUntil(20000) {model().state.value.tokens.any {it.id==id} && !model().state.value.locked}
        // Existing callers which edit other metadata must leave the stored icon intact.
        rule.runOnIdle {model().edit(id,"GitLab","",null) {}}
        rule.waitUntil(20000) {!model().state.value.busy}
        rule.runOnIdle {
            val token=checkNotNull(model().token(id))
            assertEquals("figma",token.iconId);assertEquals("GitLab",token.issuer)
            assertEquals("figma",model().state.value.tokens.single().iconId)
            OtpUri.parse(checkNotNull(model().uri(id))).use { parsed -> assertNull(parsed.iconId);assertEquals("brand-user",parsed.accountLabel) }
        }
        screenshot("brand-home.png")
        InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory().resolve("brand-flow.json")
            .writeText(JSONObject().put("passed",true).put("pid",android.os.Process.myPid()).put("manualChoice",true)
                .put("letterAndAuto",true).put("cancelPreserved",true).put("issuerRenamePreservedSelection",true)
                .put("activityReopen",true).put("standardUriHasNoIcon",true).toString(2))
    }
}

@RunWith(AndroidJUnit4::class)
class BrandResumeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun coldProcessRestoresStoredChoice() {
        val model=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
        rule.waitUntil(20000) {!model.state.value.locked && model.state.value.tokens.size==1}
        rule.onNodeWithText("brand-user").assertExists()
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val original=JSONObject(context.testEvidenceDirectory().resolve("brand-flow.json").readText())
        assertNotEquals(original.getInt("pid"),android.os.Process.myPid())
        rule.runOnIdle { assertEquals("figma",model.state.value.tokens.single().iconId);assertEquals("figma",model.token(model.state.value.tokens.single().id)?.iconId) }
        context.testEvidenceDirectory().resolve("brand-resume.json").writeText(JSONObject().put("passed",true).put("newProcess",true).toString())
    }
}
