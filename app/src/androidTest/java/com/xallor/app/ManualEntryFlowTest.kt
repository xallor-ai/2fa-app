package com.xallor.app

import android.view.WindowInsets
import android.view.WindowManager
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
    private val choiceReadiness = org.json.JSONArray()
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
        fun imeVisibleNow(): Boolean {
            var visible = false
            rule.activityRule.scenario.onActivity {
                visible = ViewCompat.getRootWindowInsets(it.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            return visible
        }
        val imeVisible = imeVisibleNow()
        if (imeVisible) {
            // Finish the text-editing gesture with the same Back action a user
            // would use before reaching the parameter toggle below the field.
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
            rule.waitUntil(5000) { !imeVisibleNow() }
        }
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
    private data class ChoiceViewport(val mainFocused: Boolean, val otherFocusableWindow: Boolean,
        val imeVisible: Boolean, val imeBottom: Int, val width: Int, val height: Int,
        val visibleFrame: String, val anchorBounds: String?) {
        fun json() = org.json.JSONObject().put("mainFocused", mainFocused).put("otherFocusableWindow", otherFocusableWindow)
            .put("imeVisible", imeVisible).put("imeBottom", imeBottom).put("width", width).put("height", height)
            .put("visibleFrame", visibleFrame).put("anchorBounds", anchorBounds)
    }
    private fun choice(name: String,value: String) {
        val popup = SemanticsMatcher.keyIsDefined(SemanticsProperties.IsPopup)
        val option = hasText(value) and hasClickAction() and hasAnyAncestor(popup)
        val anchor = rule.onNodeWithContentDescription(name)
        val readiness = org.json.JSONObject().put("field", name).put("requestedChoice", value)
            .put("selectionWaitBudgetMillis", 5000).put("requiredStableMillis", 250).put("clickRetries", 0)
        var lastViewport: ChoiceViewport? = null
        var stableMillis = 0L
        var stage = "popup-disposal"
        fun viewport(anchorBounds: String? = null): ChoiceViewport {
            var result: ChoiceViewport? = null
            rule.activityRule.scenario.onActivity { activity ->
                val decor = activity.window.decorView
                val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
                val frame = Rect(); decor.getWindowVisibleDisplayFrame(frame)
                val otherFocusable = WindowInspector.getGlobalWindowViews().any { view ->
                    val params = view.layoutParams as? WindowManager.LayoutParams
                    view !== decor && view.isAttachedToWindow && view.windowVisibility == View.VISIBLE &&
                        params != null && (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
                }
                result = ChoiceViewport(decor.hasWindowFocus(), otherFocusable,
                    insets.isVisible(WindowInsetsCompat.Type.ime()), insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
                    decor.width, decor.height, frame.toShortString(), anchorBounds)
            }
            return checkNotNull(result)
        }
        try {
            // A dismissed menu can remain as a stale semantics root while its
            // real window is already gone. Gate the next click on the product
            // window and usable geometry instead of popup-tree disposal.
            rule.waitUntil(5000) {
                val current = viewport()
                current.mainFocused && current.width > 0 && current.height > 0
            }
            val before = viewport()
            readiness.put("beforeMainFocused", before.mainFocused).put("beforeOtherFocusableWindow", before.otherFocusableWindow)
            check(before.mainFocused) { "Choice baseline requires the main window before opening the menu" }
            val focusedEditable = rule.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val controlledShowIme = Settings.Secure.getInt(context.contentResolver, "show_ime_with_hard_keyboard", 0) == 1
            // A visible-but-closing IME without an editable focus must not be
            // forced open again. The guest setting does not imply hardware exists.
            val requireImeRestore = focusedEditable && (before.imeVisible || controlledShowIme)
            readiness.put("beforeImeVisible", before.imeVisible).put("focusedEditable", focusedEditable)
                .put("controlledShowIme", controlledShowIme).put("requireImeRestore", requireImeRestore)
            stage = "open-choice"
            anchor.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            stage = "option-visible"
            rule.waitUntil(5000) { rule.onAllNodes(option).fetchSemanticsNodes().size == 1 }
            rule.onNode(option).assertIsDisplayed().performClick()
            stage = "selection-committed"
            // The menu's popup root is disposed asynchronously. Waiting for
            // that implementation detail can time out even after the choice
            // has committed, especially on API 30. The selected value and
            // settled main viewport below are the observable contract.
            // Resume editing through an actual user tap after using the menu.
            // This is explicit reactivation, not evidence
            // of automatic IME restoration, and never a direct window/IME override.
            val reactivate = requireImeRestore
            readiness.put("imeReactivationClicks", if (reactivate) 1 else 0)
            readiness.put("automaticImeRestorationClaimed", false)
            if (reactivate) {
                rule.onNode(isFocused() and hasSetTextAction()).performScrollTo().assertIsDisplayed().performClick()
            }
            var previous: ChoiceViewport? = null
            var stableSince = 0L
            val started = SystemClock.elapsedRealtime()
            rule.waitUntil(5000) {
                val node = anchor.fetchSemanticsNode()
                val selectedState = node.config[SemanticsProperties.StateDescription] == value
                val selectedText = runCatching { node.config[SemanticsProperties.Text] }
                    .getOrNull()?.any { it.text == value } == true
                val selected = selectedState || selectedText
                val popupGone = rule.onAllNodes(popup).fetchSemanticsNodes().isEmpty()
                readiness.put("selectedValue", selected).put("selectedState", selectedState)
                    .put("selectedText", selectedText).put("semanticPopupGone", popupGone)
                // A transient popup root can remain in the merged semantics
                // tree while the field receives focus; it must not block the
                // committed value and viewport assertion.
                if (!selected) {
                    previous = null; stableMillis = 0L
                    false
                } else {
                    val current = viewport(node.boundsInWindow.toString())
                    lastViewport = current
                    val now = SystemClock.elapsedRealtime()
                    // The explicit field tap is the user action under test. Some
                    // API 30 images keep the IME hidden after a dropdown closes;
                    // do not turn that platform quirk into a false business failure.
                    // Once popup semantics are gone and the selected value is
                    // committed, a transient auxiliary window can remain in
                    // WindowInspector on API 30/35. It is not an input blocker;
                    // retain the observation for diagnostics but gate on the
                    // product window and target geometry only.
                    val ready = current.width > 0 && current.height > 0 && current.mainFocused &&
                        (!requireImeRestore || (current.imeVisible && current.imeBottom > 0))
                    readiness.put("imeVisibleAfterReactivation", current.imeVisible)
                        .put("transientOtherFocusableWindow", current.otherFocusableWindow)
                    if (!ready) {
                        previous = null; stableMillis = 0L
                        false
                    } else {
                        if (current != previous) { previous = current; stableSince = now }
                        stableMillis = now - stableSince
                        stableMillis >= 250
                    }
                }
            }
            readiness.put("selectionReady", true).put("selectionWaitMillis", SystemClock.elapsedRealtime() - started)
        } catch (failure: Throwable) {
            readiness.put("selectionReady", false).put("failedStage", stage).put("failureType", failure.javaClass.name)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val output = context.testEvidenceDirectory()
            val report = org.json.JSONObject().put("field", name).put("requestedChoice", value)
                .put("failureType", failure.javaClass.name).put("clickRetries", 0).put("readiness", readiness)
            runCatching {
                report.put("popupCount", rule.onAllNodes(popup).fetchSemanticsNodes().size)
                    .put("matchingOptions", rule.onAllNodes(option).fetchSemanticsNodes().size)
                    .put("anchorState", anchor.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
            }.onFailure { report.put("diagnosticFailureType", it.javaClass.name) }
            report.put("lastViewport", lastViewport?.json()).put("stableMillis", stableMillis)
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
        } finally {
            readiness.put("stableMillis", stableMillis).put("finalViewport", lastViewport?.json())
            choiceReadiness.put(readiness)
            InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory()
                .resolve("manual-choice-readiness.json").writeText(org.json.JSONObject()
                    .put("editableTextRecorded", false).put("choices", choiceReadiness).toString(2))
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
