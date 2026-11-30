package com.xallor.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import android.view.Window
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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
        val fieldId = rule.onNodeWithText("搜索组件").fetchSemanticsNode().id
        val item = rule.onNodeWithText("activity").fetchSemanticsNode().boundsInRoot.center
        assertEquals(false, ime())
        data class Boundary(val focused: Boolean, val imeVisible: Boolean?, val observedAt: Long)
        val boundary = AtomicReference<Boundary>()
        val observed = CountDownLatch(1)
        lateinit var originalCallback: Window.Callback
        rule.activityRule.scenario.onActivity { activity ->
            val decor = activity.window.decorView
            fun owner(view: View): ViewRootForTest? {
                if (view is ViewRootForTest) return view
                if (view is ViewGroup) for (i in 0 until view.childCount) {
                    owner(view.getChildAt(i))?.let { return it }
                }
                return null
            }
            val root = checkNotNull(owner(decor))
            originalCallback = activity.window.callback
            var downs = 0
            activity.window.callback = object : Window.Callback by originalCallback {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN && ++downs == 2) {
                        // Observe the first tap's effect immediately before the
                        // second real OS touch is delivered. No Compose idle wait,
                        // keyboard override or timing-based success assumption.
                        val focused = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                            .singleOrNull { it.id == fieldId }?.config
                            ?.getOrNull(SemanticsProperties.Focused) == true
                        boundary.set(Boundary(focused, ViewCompat.getRootWindowInsets(decor)
                            ?.isVisible(WindowInsetsCompat.Type.ime()), SystemClock.uptimeMillis()))
                        observed.countDown()
                    }
                    return originalCallback.dispatchTouchEvent(event)
                }
            }
        }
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
            tap(item.x, item.y)
            val sequenceMillis = SystemClock.uptimeMillis() - started
            assertTrue("Second touch boundary was not delivered", observed.await(5, TimeUnit.SECONDS))
            val captured = checkNotNull(boundary.get())
            assertTrue("Search must be focused before the second touch", captured.focused)
            val beforeSecondTap = captured.imeVisible
            val focusVerificationMillis = captured.observedAt - started
            assertEquals("Initial IME already visible; this run did not exercise the pending-show boundary", false, beforeSecondTap)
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
        } finally { rule.activityRule.scenario.onActivity {
            it.window.callback = originalCallback
            it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } }
    }
}
