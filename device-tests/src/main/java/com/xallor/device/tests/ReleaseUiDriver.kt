package com.xallor.device.tests

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import java.nio.ByteBuffer
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** UI-only primitives and an independent RFC oracle shared by separate-UID release flows. */
abstract class ReleaseUiDriver {
    protected val app = "com.xallor.app"
    protected val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    protected fun find(selector: BySelector, timeout: Long = 15000): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), timeout)) { "Missing release UI: $selector" }
    protected fun text(value: String) = find(By.text(value))
    protected fun start(report: JSONObject, phase: String) {
        val started = SystemClock.elapsedRealtime()
        // Wait for the system's launch result before testing restored content.
        // This is a functional test, not a startup-performance acceptance gate.
        val result = device.executeShellCommand("am start -W -n $app/com.xallor.app.MainActivity")
        report.put(phase, JSONObject().put("systemResult", result)
            .put("elapsedMillis", SystemClock.elapsedRealtime() - started)
            .put("pid", device.executeShellCommand("pidof $app").trim()))
        assertTrue("System did not report a successful launch: $result", result.contains("Status: ok"))
    }
    protected fun scrollTo(value: String): UiObject2 {
        repeat(6) {
            device.findObject(By.text(value))?.let { return it }
            device.swipe(device.displayWidth/2, device.displayHeight*4/5,
                device.displayWidth/2, device.displayHeight/3, 15)
        }
        return text(value)
    }
    protected fun fill(label: String, value: String) {
        var node: UiObject2? = find(By.desc(label))
        while (node != null) {
            val edits = if (node.className == "android.widget.EditText") listOf(node)
                else node.findObjects(By.clazz("android.widget.EditText"))
            check(edits.size <= 1) { "Ambiguous editor for $label" }
            if (edits.size == 1) {
                edits.single().click()
                edits.single().text = value
                return
            }
            node = node.parent
        }
        error("No editable control associated with $label")
    }
    protected fun appLockSwitch(): UiObject2 {
        var node = find(By.desc("应用锁"))
        while (!node.isCheckable) node = requireNotNull(node.parent) { "No checkable app-lock control" }
        return node
    }
    protected fun dismissKeyboard() {
        val ime = device.executeShellCommand("settings get secure default_input_method").trim().substringBefore('/')
        assertTrue("Expected a configured system IME", ime.contains('.'))
        assertTrue("Editor must open the actual IME before Back", device.wait(Until.hasObject(By.pkg(ime)), 5000))
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.pkg(ime)), 5000))
    }
    protected fun expectedCode(epoch: Long): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec("12345678901234567890".toByteArray(Charsets.US_ASCII), "HmacSHA1"))
        val digest = mac.doFinal(ByteBuffer.allocate(8).putLong(epoch/30).array())
        val offset = digest.last().toInt() and 15
        val number = ((digest[offset].toInt() and 127) shl 24) or
            ((digest[offset+1].toInt() and 255) shl 16) or
            ((digest[offset+2].toInt() and 255) shl 8) or (digest[offset+3].toInt() and 255)
        return (number % 1000000).toString().padStart(6, '0')
    }
    protected fun assertCurrentCode() {
        // Rollover latency is covered by dedicated tests; sample this smoke test
        // away from the boundary without changing device time or accepting old codes.
        while (System.currentTimeMillis()/1000 % 30 !in 3..26) SystemClock.sleep(100)
        val before = System.currentTimeMillis()/1000
        val visible = find(By.text(Pattern.compile("[0-9]{3} [0-9]{3}"))).text.replace(" ", "")
        val after = System.currentTimeMillis()/1000
        // Only the real observation interval is accepted, not an arbitrary old counter.
        assertTrue("Release OTP differs from independent RFC computation",
            (before..after).any { expectedCode(it) == visible })
    }

}
