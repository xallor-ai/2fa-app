package com.xallor.app

import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt

/** A new bounded UI precondition, not a retry or an extension of a business deadline. */
internal class PhysicalClickReadiness(
    private val rule: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val receiptName: String,
) {
    enum class ImePhase { EDITING, HIDDEN }
    private val calls = JSONArray()
    init {
        require(receiptName in setOf("physical-click-local-first-save.json", "physical-click-backup-home.json",
            "physical-click-backup-restore.json", "physical-click-auto-sync-login.json", "physical-click-account-ui.json"))
    }
    private data class Viewport(val focused: Boolean, val otherFocusable: Boolean, val ime: Boolean, val imeBottom: Int,
        val width: Int, val height: Int, val decorLeft: Int, val decorTop: Int,
        val frameLeft: Int, val frameTop: Int, val frameRight: Int, val frameBottom: Int) {
        val safeBottom get() = min(frameBottom, decorTop + height - imeBottom)
        fun json() = JSONObject().put("mainFocused", focused).put("otherFocusableOwnRoot", otherFocusable)
            .put("imeVisible", ime).put("imeBottom", imeBottom).put("width", width).put("height", height)
            .put("decorLeft", decorLeft).put("decorTop", decorTop).put("frameLeft", frameLeft).put("frameTop", frameTop)
            .put("frameRight", frameRight).put("frameBottom", frameBottom).put("safeBottom", safeBottom)
    }
    private data class Geometry(val viewport: Viewport, val root: Rect, val window: Rect, val enabled: Boolean)
    private fun viewport(): Viewport {
        var result: Viewport? = null
        rule.activityRule.scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
            val frame = AndroidRect(); decor.getWindowVisibleDisplayFrame(frame)
            val screen = IntArray(2); decor.getLocationOnScreen(screen)
            val window = IntArray(2); decor.getLocationInWindow(window)
            // Android's visible frame is in screen coordinates; Semantics bounds are in window coordinates.
            frame.offset(window[0] - screen[0], window[1] - screen[1])
            val other = WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams as? WindowManager.LayoutParams
                view !== decor && view.isAttachedToWindow && view.windowVisibility == View.VISIBLE &&
                    params != null && (params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
            }
            result = Viewport(decor.hasWindowFocus(), other, insets.isVisible(WindowInsetsCompat.Type.ime()),
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom, decor.width, decor.height, window[0], window[1],
                frame.left, frame.top, frame.right, frame.bottom)
        }
        return checkNotNull(result)
    }
    fun click(node: SemanticsNodeInteraction, scrollOnce: Boolean, imePhase: ImePhase) {
        val receipt = JSONObject().put("call", calls.length() + 1).put("imePhase", imePhase.name)
            .put("newClickPreconditionBudgetMillis", 5000).put("requiredStableMillis", 250)
            .put("editableTextRecorded", false).put("source", "compose-view-root-touch")
        var scrollToCalls = 0; var clickAttempts = 0; var ready = false; var injectionReturned = false
        var lastViewport: Viewport? = null; var lastGeometry: Geometry? = null
        var viewportStableMillis = 0L; var geometryStableMillis = 0L
        var primaryFailure: Throwable? = null
        val started = SystemClock.elapsedRealtime()
        try {
            val before = viewport()
            val focusedEditable = rule.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val controlledShowIme = Settings.Secure.getInt(context.contentResolver, "show_ime_with_hard_keyboard", 0) == 1
            // The hardware-keyboard setting only permits an IME; it does not
            // prove that the IME is visible in this frame. Use the actual
            // insets observation so a pending IME show cannot deadlock the
            // bounded readiness gate.
            val expectIme = imePhase == ImePhase.EDITING && focusedEditable && before.ime
            receipt.put("beforeImeVisible", before.ime).put("focusedEditable", focusedEditable)
                .put("controlledShowIme", controlledShowIme).put("expectedImeVisible", expectIme)
            var previousViewport: Viewport? = null; var viewportSince = 0L
            var previousGeometry: Geometry? = null; var geometrySince = 0L
            val remaining = started + 5000 - SystemClock.elapsedRealtime()
            check(remaining > 0) { "Click precondition expired before polling" }
            rule.waitUntil(remaining) {
                val current = viewport(); lastViewport = current
                val now = SystemClock.elapsedRealtime()
                val windowReady = current.focused && current.width > 0 && current.height > 0 &&
                    if (imePhase == ImePhase.EDITING) current.ime && current.imeBottom > 0
                    else !current.otherFocusable && !current.ime && current.imeBottom == 0
                if (!windowReady) {
                    previousViewport = null; previousGeometry = null; viewportStableMillis = 0; geometryStableMillis = 0
                    false
                } else {
                    val target = node.fetchSemanticsNode()
                    var ancestor: androidx.compose.ui.semantics.SemanticsNode? = target
                    var enabled = true
                    while (ancestor != null) {
                        if (ancestor.config.contains(SemanticsProperties.Disabled)) { enabled = false; break }
                        ancestor = ancestor.parent
                    }
                    val geometry = Geometry(current, target.boundsInRoot, target.boundsInWindow, enabled)
                    lastGeometry = geometry
                    // Match InjectionScope's rounded clipped visibleSize and its center, without changing the gesture.
                    val width = geometry.root.width.roundToInt(); val height = geometry.root.height.roundToInt()
                    val centerX = geometry.window.left + width / 2f; val centerY = geometry.window.top + height / 2f
                    val centerSafe = width > 0 && height > 0 && geometry.window.width > 0 && geometry.window.height > 0 &&
                        centerX >= current.frameLeft && centerX < current.frameRight &&
                        centerY >= current.frameTop && centerY < current.safeBottom
                    receipt.put("targetEnabled", enabled).put("clippedCenterSafe", centerSafe)
                    // Keep scrolling while IME covers the clipped center; one pass is not enough on short emulators.
                    if (scrollOnce && !centerSafe && scrollToCalls < 4) {
                        if (current != previousViewport) { previousViewport = current; viewportSince = now }
                        viewportStableMillis = now - viewportSince
                        if (viewportStableMillis >= 250) {
                            scrollToCalls++
                            node.performScrollTo()
                            previousGeometry = null; geometryStableMillis = 0
                        }
                        false
                    } else if (!enabled || !centerSafe) {
                        previousGeometry = null; geometryStableMillis = 0
                        false
                    } else {
                        if (geometry != previousGeometry) { previousGeometry = geometry; geometrySince = now }
                        geometryStableMillis = now - geometrySince
                        geometryStableMillis >= 250
                    }
                }
            }
            ready = true
            node.assertIsDisplayed().assertIsEnabled()
            clickAttempts++
            node.performClick()
            injectionReturned = true
        } catch (failure: Throwable) {
            primaryFailure = failure
            receipt.put("failureType", failure.javaClass.name)
            throw failure
        } finally {
            receipt.put("ready", ready).put("scrollToCalls", scrollToCalls).put("clickAttempts", clickAttempts)
                .put("gestureInjectionReturned", injectionReturned).put("elapsedMillis", SystemClock.elapsedRealtime() - started)
                .put("viewportStableMillis", viewportStableMillis).put("geometryStableMillis", geometryStableMillis)
                .put("finalViewport", lastViewport?.json()).put("clippedBoundsInRoot", lastGeometry?.root?.toString())
                .put("clippedBoundsInWindow", lastGeometry?.window?.toString())
            calls.put(receipt)
            try {
                InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory()
                    .resolve(receiptName).writeText(JSONObject().put("calls", calls).toString(2))
            } catch (failure: Throwable) {
                primaryFailure?.addSuppressed(failure) ?: throw failure
            }
        }
    }
}
