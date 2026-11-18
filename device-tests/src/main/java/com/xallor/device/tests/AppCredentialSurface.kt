package com.xallor.device.tests

import android.os.SystemClock
import androidx.test.uiautomator.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.regex.Pattern

/** Real App credential UI only; distinct from the initial device Keyguard precondition. */
internal class AppCredentialSurface(private val device: UiDevice) {
    private val systemPackages = Pattern.compile("com\\.android\\.(settings|systemui)")
    private val legacySelector = By.pkg(systemPackages).clazz("android.widget.EditText")
    private val containerId = "com.android.systemui:id/compose_credential_view"
    private val titles = setOf("解锁 Xallor", "验证后导出备份")
    private val events = JSONArray()
    private data class Surface(val mode: String, val editor: UiObject2? = null, val title: String? = null)
    fun proof() = JSONObject().put("proofVersion", 1).put("events", events)
    private fun visible(node: UiObject2) = node.visibleBounds.width() > 0 && node.visibleBounds.height() > 0
    private fun one(nodes: List<UiObject2>): UiObject2? {
        val shown = nodes.filter(::visible)
        check(shown.size <= 1) { "Ambiguous system credential control" }
        return shown.singleOrNull()
    }
    private fun child(container: UiObject2, selector: BySelector) = one(container.findObjects(selector))
    private fun identity(container: UiObject2): String? {
        if (child(container, By.pkg("com.android.systemui").res("logo_description").text("Xallor 2FA")) == null) return null
        val title = child(container, By.pkg("com.android.systemui").res("title")) ?: return null
        return title.text.takeIf { it in titles }
    }
    private fun clickableInside(container: UiObject2, leaf: UiObject2): UiObject2? {
        var node: UiObject2? = leaf
        while (node != null && node.resourceName != containerId) {
            if (node.applicationPackage != "com.android.systemui") return null
            if (node.isClickable && node.isEnabled && visible(node) &&
                node.visibleBounds.contains(leaf.visibleBounds) && container.visibleBounds.contains(node.visibleBounds)) return node
            node = node.parent
        }
        return null
    }
    private fun digit(container: UiObject2, value: Char): UiObject2? {
        val pad = child(container, By.pkg("com.android.systemui").res("cred_pin_pad")) ?: return null
        val label = child(pad, By.pkg("com.android.systemui").clazz("android.widget.TextView").text(value.toString())) ?: return null
        return clickableInside(container, label)?.takeIf { pad.visibleBounds.contains(it.visibleBounds) }
    }
    private fun control(container: UiObject2, description: String): UiObject2? {
        val label = child(container, By.pkg("com.android.systemui").desc(description)) ?: return null
        return clickableInside(container, label)
    }
    private fun detect(): Surface? {
        val legacy = device.findObjects(legacySelector).filter(::visible)
        val numeric = device.findObjects(By.pkg("com.android.systemui").res(containerId)).filter(::visible)
        check(legacy.size <= 1 && numeric.size <= 1 && !(legacy.isNotEmpty() && numeric.isNotEmpty())) {
            "Ambiguous or mixed App credential surfaces"
        }
        legacy.singleOrNull()?.let { return Surface("legacy-edittext", editor = it) }
        val container = numeric.singleOrNull() ?: return null
        val title = identity(container) ?: return null
        val buttons = ('0'..'9').map { digit(container, it) ?: return null }
        val enter = control(container, "Enter") ?: return null
        val cancel = control(container, "Cancel") ?: return null
        if ((buttons + enter + cancel).map { it.visibleBounds.toShortString() }.distinct().size != 12) return null
        return Surface("systemui-numeric", title = title)
    }
    private fun await(timeout: Long, description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Missing App credential state: $description" }
            SystemClock.sleep(50)
        }
    }
    private fun surface(timeout: Long = 20000): Surface {
        var found: Surface? = null
        await(timeout, "recognized credential surface") { detect().also { found = it } != null }
        return checkNotNull(found)
    }
    fun awaitPresent(timeout: Long = 20000) { surface(timeout) }
    /** Partial keypad/editor disappearance is not evidence that authentication closed. */
    private fun present(): Boolean = device.hasObject(legacySelector) ||
        listOf(containerId, "com.android.systemui:id/biometric_prompt_constraint_layout", "com.android.systemui:id/panel")
            .any { device.hasObject(By.pkg("com.android.systemui").res(it)) } ||
        titles.any { device.hasObject(By.pkg(systemPackages).text(it)) }
    private fun gone(timeout: Long = 20000) { await(timeout, "all credential surfaces gone") { !present() } }
    private fun action(surface: Surface, kind: String): JSONObject {
        val event = JSONObject().put("mode", surface.mode).put("action", kind).put("systemPackageBound", true)
        if (surface.mode == "systemui-numeric") event.put("appIdentityBound", true).put("completeNumericPad", true)
        else event.put("legacyEditorCount", 1)
        events.put(event)
        return event
    }
    private fun numericContainer(expectedTitle: String): UiObject2 {
        val container = checkNotNull(one(device.findObjects(By.pkg("com.android.systemui").res(containerId))))
        check(identity(container) == expectedTitle) { "App credential identity changed" }
        check(device.findObjects(legacySelector).none(::visible)) { "Unexpected mixed credential surface" }
        return container
    }
    private fun submit(surface: Surface, pin: String, event: JSONObject) {
        require(pin == "123456" || pin == "000000") { "Only public fixture PINs are supported" }
        var inputs = 0; var enters = 0
        try {
            if (surface.mode == "legacy-edittext") {
                checkNotNull(surface.editor).text = pin; inputs++
                check(device.pressEnter()); enters++
            } else {
                val title = checkNotNull(surface.title)
                for (value in pin) {
                    val container = numericContainer(title)
                    checkNotNull(digit(container, value)) { "Numeric credential control changed" }.click()
                    inputs++
                }
                val container = numericContainer(title)
                checkNotNull(control(container, "Enter")) { "Numeric credential Enter changed" }.click(); enters++
            }
        } finally { event.put("inputActions", inputs).put("enterActions", enters) }
    }
    fun correctPin() {
        val surface = surface(); val event = action(surface, "correct-pin")
        try {
            submit(surface, "123456", event); gone()
            event.put("surfaceGone", true)
        } catch (failure: Throwable) { event.put("failureType", failure.javaClass.name); throw failure }
    }
    fun wrongPin() {
        val surface = surface(15000); val event = action(surface, "wrong-pin")
        try {
            submit(surface, "000000", event)
            checkNotNull(device.wait(Until.findObject(By.pkg(systemPackages).text(Pattern.compile("(?i).*(wrong|incorrect).*"))), 15000)) {
                "Missing wrong PIN rejection"
            }
            awaitPresent(15000); check(present())
            event.put("wrongErrorObserved", true).put("surfaceStillVisible", true)
        } catch (failure: Throwable) { event.put("failureType", failure.javaClass.name); throw failure }
    }
    fun cancel(trace: JSONArray) {
        val surface = surface(); val event = action(surface, "cancel"); var controls = 0
        try {
            if (surface.mode == "systemui-numeric") {
                val container = numericContainer(checkNotNull(surface.title))
                checkNotNull(control(container, "Cancel")) { "Numeric credential Cancel changed" }.click()
                controls++; trace.put("systemui-numeric-cancel")
            } else {
                device.pressBack(); controls++; trace.put("back")
                val deadline = SystemClock.elapsedRealtime() + 1500
                while (present() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
                if (present()) { device.pressBack(); controls++; trace.put("back-after-ime") }
                val background = By.pkg("com.android.systemui").desc("Tap to cancel authentication")
                device.wait(Until.findObject(background), 1500)?.let { it.click(); controls++; trace.put("system-prompt-cancel") }
            }
            gone()
            check(device.wait(Until.gone(By.pkg("com.android.systemui").desc("Tap to cancel authentication")), 5000))
            event.put("surfaceGone", true)
        } catch (failure: Throwable) { event.put("failureType", failure.javaClass.name); throw failure }
        finally { event.put("controlActions", controls) }
    }
}
