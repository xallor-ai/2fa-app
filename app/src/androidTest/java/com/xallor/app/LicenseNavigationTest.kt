package com.xallor.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Actual touch events enter search and immediately select a visible component.
 * No text injection, forced keyboard dismissal, second Back, or mock input service. */
@RunWith(AndroidJUnit4::class)
class LicenseNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }

    @Test fun focusedSearchWithPendingImeToDetailAndBackReturnsToList() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val evidence = context.testEvidenceDirectory()
        fun visible(text: String) = rule.waitUntil(10000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        fun ime(): Boolean? {
            var result: Boolean? = null
            rule.activityRule.scenario.onActivity {
                result = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime())
            }
            return result
        }
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("Xallor 2FA").performScrollTo().performClick()
        visible("开源许可")
        rule.onNodeWithText("开源许可").performScrollTo().performClick()
        visible("activity")
        val field = rule.onNodeWithText("搜索组件").fetchSemanticsNode().boundsInRoot.center
        val item = rule.onNodeWithText("activity").fetchSemanticsNode().boundsInRoot.center
        assertEquals(false, ime())
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try {
            fun tap(x: Float, y: Float) {
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, false)) }
                    finally { event.recycle() }
                    if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(16)
                }
            }
            val started = SystemClock.uptimeMillis()
            tap(field.x, field.y)
            val focusCheckStarted = SystemClock.uptimeMillis()
            rule.onNodeWithText("搜索组件").assertIsFocused()
            val beforeSecondTap = ime()
            val focusVerificationMillis = SystemClock.uptimeMillis() - focusCheckStarted
            assertEquals("Initial IME already visible; this run did not exercise the pending-show boundary", false, beforeSecondTap)
            tap(item.x, item.y)
            val sequenceMillis = SystemClock.uptimeMillis() - started
            // Focus + hidden IME above establish the actual boundary. Wall time also
            // includes test-thread synchronization, so it is evidence, not a latency gate.
            visible("许可详情")
            rule.waitUntil(10000) { ime() == false }
            // A queued initial show may arrive after the first hidden snapshot.
            val stableStart = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - stableStart < 1000) {
                assertEquals("IME appeared on the read-only detail", false, ime())
                SystemClock.sleep(50)
            }
            val stableMillis = SystemClock.uptimeMillis() - stableStart
            captureVisibleScreenshot(device, evidence.resolve("about-rapid-license.png"))
            device.pressBack()
            visible("搜索组件")
            rule.onNodeWithText("activity").assertExists()
            rule.onNodeWithText("许可详情").assertDoesNotExist()
            device.pressBack()
            visible("版本")
            evidence.resolve("license-rapid-navigation.json").writeText(JSONObject()
                .put("passed", true).put("actualTouchEvents", true).put("touchSequenceElapsedMillis", sequenceMillis)
                .put("focusVerificationMillis", focusVerificationMillis)
                .put("searchFocusConfirmedBeforeSecondTap", true)
                .put("imeVisibleBeforeSecondTap", beforeSecondTap)
                .put("hiddenImeStableMillis", stableMillis)
                .put("singleBackToList", true).put("forcedKeyboardDismissal", false).toString(2))
        } catch (error: Throwable) {
            runCatching {
                evidence.resolve("rapid-failure-semantics.txt").writeText(rule.onRoot().printToString())
                captureVisibleScreenshot(device, evidence.resolve("about-rapid-failure.png"))
            }
            throw error
        } finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }
}
