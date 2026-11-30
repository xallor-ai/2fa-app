package com.xallor.app

import android.graphics.Rect
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject

private data class InputViewport(val ime: Boolean, val imeBottom: Int, val width: Int,
    val height: Int, val visibleFrame: String)

/** Ordinary editing with the actual system IME open. Pending-show gestures are a
 * different boundary; no hidden-keyboard fallback or repeated save click here. */
internal fun AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>
    .editDetailAccountAndSave(value: String, scenario: String) {
    check(scenario in setOf("local", "groups", "backup", "legacy"))
    val mode=InstrumentationRegistry.getArguments().getString("detailInputMode") ?: "settled"
    check(mode in setOf("settled", "immediate"))
    val report=JSONObject().put("inputMode",mode).put("forcedKeyboardDismissal",false).put("saveClicks",0)
    fun viewport(): InputViewport {
        var result: InputViewport?=null
        activityRule.scenario.onActivity { host ->
            val view=host.window.decorView
            val insets=checkNotNull(ViewCompat.getRootWindowInsets(view))
            val rect=Rect();view.getWindowVisibleDisplayFrame(rect)
            result=InputViewport(insets.isVisible(WindowInsetsCompat.Type.ime()),
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,view.width,view.height,rect.toShortString())
        }
        return checkNotNull(result)
    }
    try {
        val field=onNodeWithContentDescription("账号名称")
        if(mode=="immediate") {
            // Preserve the original sequence as an independently runnable boundary.
            // No IME observation or extra wait before the original actions.
            field.performTextReplacement(value)
            // Scroll the owning vertical container. Scrolling the text node
            // itself can leave the action clipped while the IME resizes it.
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("保存更改"))
            val save = onNodeWithText("保存更改")
            save.assertIsDisplayed().performClick()
            report.put("saveClicks",1).put("inputAndClickPerformed",true)
            return
        }
        field.performScrollTo().assertIsDisplayed().performClick()
        field.assertIsFocused()
        val started=SystemClock.elapsedRealtime()
        var previous: InputViewport?=null
        var stableSince=started
        waitUntil(10000) {
            val current=viewport();val now=SystemClock.elapsedRealtime()
            if(current!=previous) {previous=current;stableSince=now}
            current.ime && current.imeBottom>0 && now-stableSince>=250
        }
        report.put("waitMillis",SystemClock.elapsedRealtime()-started)
            .put("stableViewportMillis",SystemClock.elapsedRealtime()-stableSince)
            .put("readyViewport",previous.toString())
        field.performTextReplacement(value)
        field.assertIsFocused().assertTextContains(value)
        val save=onNodeWithText("保存更改")
        save.performScrollTo().assertIsDisplayed().assertIsEnabled()
        val beforeClick=viewport()
        check(beforeClick.ime && beforeClick.imeBottom>0) {"Expected the real IME to remain open while saving"}
        report.put("imeVisibleAtClick",true).put("viewportAtClick",beforeClick.toString())
            .put("buttonInWindow",save.fetchSemanticsNode().boundsInWindow.toString())
        save.performClick()
        report.put("saveClicks",1).put("inputAndClickPerformed",true)
    } catch(failure: Throwable) {
        report.put("failure",failure.toString())
        throw failure
    } finally {
        InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory()
            .resolve("detail-input-$scenario.json").writeText(report.toString(2))
    }
}
