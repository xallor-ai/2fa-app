package com.xallor.app

import android.view.WindowInsets
import android.view.WindowManager
import android.graphics.BitmapFactory
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.importer.OtpUri
import com.xallor.model.*
import com.xallor.otp.Base32
import com.xallor.otp.Totp
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Actual form -> ViewModel -> encrypted local journal. Public RFC seeds; not backend acceptance. */
@RunWith(AndroidJUnit4::class)
class ManualEntryFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {@JvmStatic @BeforeClass fun fixture()=BackupFlowTest.resetDedicatedDebugFixture()}
    private fun model()=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
    private fun field(name: String,value: String) {
        // Opening the first form waits for the real encrypted journal on Dispatchers.IO.
        rule.waitUntil(20000) {rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()}
        rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    }
    private fun advanced(expanded: Boolean) {
        val expected=if(expanded) "已展开" else "已收起"
        val previous=if(expanded) "已收起" else "已展开"
        val node=rule.onNodeWithContentDescription("高级参数")
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,previous))
        node.performScrollTo().assertIsDisplayed().performClick()
        try {
            // A second toggle must not race the first composition. One click only;
            // keep the requested transition as an assertion, never retry a missed tap.
            rule.waitUntil(5000) {node.fetchSemanticsNode().config[SemanticsProperties.StateDescription]==expected}
        } catch (failure: Throwable) {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            context.testEvidenceDirectory().resolve("manual-transition-semantics.txt")
                .writeText(rule.onRoot(useUnmergedTree=true).printToString())
            rule.activityRule.scenario.onActivity {it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
            try {captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
                context.testEvidenceDirectory().resolve("manual-transition-failure.png"))}
            finally {rule.activityRule.scenario.onActivity {it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
            throw failure
        }
    }
    private fun choice(name: String,value: String) {
        val popup = SemanticsMatcher.keyIsDefined(SemanticsProperties.IsPopup)
        val option = hasText(value) and hasClickAction() and hasAnyAncestor(popup)
        val anchor = rule.onNodeWithContentDescription(name)
        try {
            // An exiting popup can still intercept the next anchor's touch.
            // Wait for real window disposal, never retry a potentially missed click.
            rule.waitUntil(5000) { rule.onAllNodes(popup).fetchSemanticsNodes().isEmpty() }
            anchor.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            rule.waitUntil(5000) { rule.onAllNodes(option).fetchSemanticsNodes().size == 1 }
            rule.onNode(option).assertIsDisplayed().performClick()
            rule.waitUntil(5000) {
                anchor.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == value &&
                    rule.onAllNodes(popup).fetchSemanticsNodes().isEmpty()
            }
        } catch (failure: Throwable) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val output = context.testEvidenceDirectory()
            val report = org.json.JSONObject().put("field", name).put("requestedChoice", value)
                .put("failureType", failure.javaClass.name).put("clickRetries", 0)
            runCatching {
                report.put("popupCount", rule.onAllNodes(popup).fetchSemanticsNodes().size)
                    .put("matchingOptions", rule.onAllNodes(option).fetchSemanticsNodes().size)
                    .put("anchorState", anchor.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            }.onFailure { report.put("diagnosticFailureType", it.javaClass.name) }
            output.resolve("manual-choice-failure.json").writeText(report.toString(2))
            // This fixture contains only the public RFC seed; preserve all popup roots.
            runCatching {
                val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true)
                output.resolve("manual-choice-semantics.txt").writeText(
                    roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() })
                rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                try { captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()), output.resolve("manual-choice-failure.png")) }
                finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
            }
            throw failure
        }
    }
    @Test fun advancedParametersValidationResetAndEncryptedReopen() {
        val publicSeed=Base32.encode("1234567890123456789012345678901234567890123456789012345678901234".toByteArray())
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("手动输入").performClick()
        field("服务名称","Example");field("账号名称","advanced-user");field("密钥",publicSeed)
        rule.onNodeWithContentDescription("算法").assertDoesNotExist()
        advanced(true);choice("算法","SHA-512");choice("位数","8 位");field("周期（秒）","0")
        rule.onNodeWithText("请输入 1–86400 之间的整数").assertExists()
        rule.onNodeWithText("保存令牌").assertIsNotEnabled()
        assertTrue(model().state.value.tokens.isEmpty())
        advanced(false);rule.onNodeWithText("请输入 1–86400 之间的整数").assertExists();advanced(true)
        field("周期（秒）","45")
        advanced(false);rule.onNodeWithText("SHA-512 · 8 位 · 45 秒").assertExists();advanced(true)
        rule.onNodeWithText("恢复默认参数").performScrollTo().performClick()
        rule.onNodeWithContentDescription("周期（秒）").assertTextContains("30")
        rule.onNodeWithText("SHA-1 · 6 位 · 30 秒").assertExists()
        rule.onNodeWithContentDescription("账号名称").assertTextContains("advanced-user")
        rule.onNodeWithContentDescription("密钥").assertTextContains(publicSeed)
        choice("算法","SHA-512");choice("位数","8 位");field("周期（秒）","45")
        rule.activityRule.scenario.onActivity {
            it.window.insetsController?.hide(WindowInsets.Type.ime())
            it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        rule.onNodeWithContentDescription("算法").performScrollTo();rule.waitForIdle()
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        try {
            val file=context.testEvidenceDirectory().resolve("manual-advanced.png")
            val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            captureVisibleScreenshot(device,file)
        }
        finally {rule.activityRule.scenario.onActivity {it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
        advanced(false);rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.waitUntil(20000) {model().state.value.tokens.size==1 && !model().state.value.busy}
        val id=model().state.value.tokens.single().id
        rule.activityRule.scenario.recreate()
        rule.waitUntil(20000) {model().state.value.tokens.any {it.id==id} && !model().state.value.locked}
        rule.runOnIdle {
            val token=checkNotNull(model().token(id))
            assertEquals(OtpParameters(OtpAlgorithm.SHA512,8,45),token.parameters)
            assertEquals("90693936",Totp.generate(token.secret,token.parameters,59))
            OtpUri.parse(checkNotNull(model().uri(id))).use {exported->
                assertEquals(token.parameters,exported.parameters)
                assertEquals("advanced-user",exported.accountLabel)
            }
        }
        rule.onNodeWithContentDescription("添加令牌").performClick();rule.onNodeWithText("手动输入").performClick()
        rule.onNodeWithText("SHA-1 · 6 位 · 30 秒").assertExists()
        rule.onNodeWithContentDescription("密钥").assertTextEquals("")
    }
}

/** Run separately after android-device-tests.py force-stops and cold-starts the APK.
 * No fixture reset: the seed and parameters must come from the preceding real UI save. */
@RunWith(AndroidJUnit4::class)
class ManualEntryResumeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun coldProcessReadsSavedAdvancedParameters() {
        val model=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
        rule.waitUntil(20000) {!model.state.value.locked && !model.state.value.busy && model.state.value.tokens.size==1}
        rule.onNodeWithText("advanced-user").assertExists()
        rule.runOnIdle {
            val token=checkNotNull(model.token(model.state.value.tokens.single().id))
            assertEquals("Example",token.issuer)
            assertEquals("advanced-user",token.accountLabel)
            assertEquals(OtpParameters(OtpAlgorithm.SHA512,8,45),token.parameters)
            assertEquals("90693936",Totp.generate(token.secret,token.parameters,59))
            OtpUri.parse(checkNotNull(model.uri(token.id))).use {exported->
                assertEquals(token.parameters,exported.parameters)
                assertEquals("advanced-user",exported.accountLabel)
            }
        }
    }
}
