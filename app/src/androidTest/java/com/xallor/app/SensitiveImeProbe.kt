package com.xallor.app

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/** Reads the actual separate-UID IME report, never substitutes a Compose input service. */
internal class SensitiveImeProbe<A : ComponentActivity>(private val rule: AndroidComposeTestRule<ActivityScenarioRule<A>, A>, private val scroll: Boolean = true) {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val samples = JSONArray()

    fun sample(field: String, sensitive: Boolean, numeric: Boolean = false, tag: String = field) {
        val node = rule.onNodeWithContentDescription(field)
        if (scroll && field != "搜索账号") node.performScrollTo()
        node.performClick()
        // Restart the actual OS input connection after prefilling public text. Otherwise initial
        // surrounding-text checks might only inspect the empty field's earlier EditorInfo.
        rule.activityRule.scenario.onActivity { activity ->
            fun editor(view: View): View? {
                if (view.onCheckIsTextEditor()) return view
                if (view is ViewGroup) for (index in 0 until view.childCount) editor(view.getChildAt(index))?.let { return it }
                return null
            }
            val view = requireNotNull(editor(activity.window.decorView))
            val manager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            manager.restartInput(view)
            manager.showSoftInput(view, 0)
        }
        val button = device.wait(Until.findObject(By.text("检查输入")), 10000)
        assertNotNull("OS-bound test IME missing", button)
        val started = SystemClock.elapsedRealtime()
        button!!.click()
        var sample: JSONObject? = null
        rule.waitUntil(15000) {
            sample = runCatching { JSONObject(device.executeShellCommand("run-as com.xallor.device.tests cat files/test-evidence/ime-probe.json")) }.getOrNull()
            (sample?.optLong("sampleStartedElapsed") ?: -1) >= started
        }
        val record = requireNotNull(sample).put("field", tag).put("expectedSensitive", sensitive)
        samples.put(record)
        assertEquals("com.xallor.app.debug", record.getString("packageName"))
        assertNotEquals(Process.myUid(), record.getInt("imeUid"))
        val type = record.getInt("inputType")
        val options = record.getInt("imeOptions")
        if (sensitive) {
            for (flag in listOf(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, EditorInfo.IME_FLAG_NO_FULLSCREEN, EditorInfo.IME_FLAG_NO_EXTRACT_UI))
                assertEquals("$tag IME privacy flag missing", flag, options and flag)
            val expected = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            assertEquals("$tag password input class/suggestion policy", expected, type)
            for (key in listOf("initialBeforeLength", "initialAfterLength", "initialSelectedLength", "beforeLength", "afterLength", "selectedLength", "extractedLength"))
                assertTrue("$tag exposed $key", record.getInt(key) <= 0)
            if (record.has("surroundingLength")) assertTrue(record.getInt("surroundingLength") <= 0)
        } else {
            assertTrue("Control must expose actual public text; null connection is not a pass",
                listOf("beforeLength", "afterLength", "selectedLength").any { record.getInt(it) > 0 })
            assertTrue("Control must support extracted text", record.getInt("extractedLength") > 0)
            assertTrue("Control initial EditorInfo must contain the prefilled public text",
                listOf("initialBeforeLength", "initialAfterLength", "initialSelectedLength").any { record.getInt(it) > 0 })
        }
    }

    fun typeAndDelete(field: String, original: String) {
        device.findObject(By.text("输入样例")).click()
        rule.onNodeWithContentDescription(field).assertTextContains(original + "123456")
        device.findObject(By.text("退格样例")).click()
        rule.onNodeWithContentDescription(field).assertTextContains(original + "12345")
    }

    fun save(name: String, passed: Boolean) {
        InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory().resolve(name).writeText(JSONObject()
            .put("passed", passed).put("actualSystemBoundIme", true).put("contentLogged", false)
            .put("samples", samples).toString(2))
    }
}
