package com.xallor.device.tests

import android.os.SystemClock
import android.os.PowerManager
import android.app.KeyguardManager
import android.view.KeyEvent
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
    private var initialDevicePreparationAttempted = false
    /** Initial environment preparation only; later App authentication must remain observable. */
    protected fun prepareOwnedInitialDevice(report: JSONObject) {
        check(!initialDevicePreparationAttempted) { "Initial device preparation may run only once" }
        initialDevicePreparationAttempted = true
        val proof = JSONObject().put("proofVersion", 1).put("boundary", "before-initial-app-launch")
            .put("initialOnly", true).put("passed", false)
        report.put("initialDevicePrecondition", proof)
        val started = SystemClock.elapsedRealtime(); val deadline = started + 20000
        var wakes = 0; var swipes = 0; var devicePins = 0; var selectorMatches = 0
        var challenge = false; var pinInitiallyVisible = false
        var sampleState: (() -> JSONObject)? = null
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val marker = InstrumentationRegistry.getArguments().getString("ownedInitialCredential") == "new-public-emulator-pin"
            proof.put("ownershipMarkerAccepted", marker)
            check(marker && context.packageName == "com.xallor.device.tests") { "Newly owned emulator credential marker required" }
            val emulator = device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1"
            proof.put("emulatorGuard", emulator); check(emulator) { "Initial credential UI is emulator-only" }
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            val power = context.getSystemService(PowerManager::class.java)
            fun state() = JSONObject().put("interactive", power.isInteractive).put("deviceSecure", keyguard.isDeviceSecure)
                .put("deviceLocked", keyguard.isDeviceLocked).put("keyguardShowing", keyguard.isKeyguardLocked)
            sampleState = { state() }
            fun awaitState(description: String, condition: () -> Boolean) {
                while (!condition()) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Initial device precondition timed out: $description" }
                    SystemClock.sleep(50)
                }
                check(SystemClock.elapsedRealtime() <= deadline) { "Initial device precondition exceeded its budget" }
                check(keyguard.isDeviceSecure) { "Owned secure credential disappeared" }
            }
            val pinSelector = By.pkg("com.android.systemui").res("com.android.systemui:id/pinEntry")
            fun visiblePins(): List<UiObject2> {
                val pins = device.findObjects(pinSelector).filter { it.visibleBounds.width() > 0 && it.visibleBounds.height() > 0 }
                check(pins.size <= 1) { "Ambiguous initial SystemUI credential field" }
                return pins
            }
            val before = state(); proof.put("before", before)
            check(before.getBoolean("deviceSecure")) { "Owned secure credential required" }
            challenge = before.getBoolean("deviceLocked")
            if (!before.getBoolean("interactive")) { wakes++; device.wakeUp() }
            awaitState("interactive") { power.isInteractive }
            val awake = state(); proof.put("afterWake", awake)
            challenge = challenge || awake.getBoolean("deviceLocked")
            pinInitiallyVisible = visiblePins().size == 1
            challenge = challenge || pinInitiallyVisible
            if (!pinInitiallyVisible && awake.getBoolean("keyguardShowing")) {
                check(SystemClock.elapsedRealtime() < deadline && keyguard.isKeyguardLocked)
                swipes++
                check(device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                    device.displayWidth / 2, device.displayHeight / 5, 20)) { "Initial keyguard swipe failed" }
            }
            val revealed = state(); proof.put("afterReveal", revealed)
            challenge = challenge || revealed.getBoolean("deviceLocked")
            if (challenge) {
                awaitState("unique visible SystemUI PIN") { visiblePins().size == 1 }
                selectorMatches = visiblePins().size
                check(keyguard.isDeviceLocked && keyguard.isKeyguardLocked && selectorMatches == 1)
                proof.put("pinEntryResource", "com.android.systemui:id/pinEntry")
                devicePins++
                for (key in intArrayOf(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3,
                    KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6)) {
                    check(SystemClock.elapsedRealtime() < deadline && keyguard.isDeviceSecure)
                    check(device.pressKeyCode(key)) { "Initial credential key injection failed" }
                }
                check(keyguard.isDeviceLocked && keyguard.isKeyguardLocked && visiblePins().size == 1) {
                    "Initial PIN surface changed before Enter"
                }
                check(device.pressEnter()) { "Initial credential Enter injection failed" }
            } else proof.put("pinEntryResource", JSONObject.NULL)
            awaitState("unlocked") { power.isInteractive && !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked }
            proof.put("final", state()).put("passed", true)
        } catch (failure: Throwable) {
            proof.put("failureType", failure.javaClass.name)
            throw failure
        } finally {
            runCatching { sampleState?.invoke()?.let { proof.put("final", it) } }
                .onFailure { proof.put("finalStateObservationFailureType", it.javaClass.name) }
            proof.put("startedElapsed", started).put("finishedElapsed", SystemClock.elapsedRealtime())
                .put("wakeCalls", wakes).put("swipeCalls", swipes).put("devicePinInputs", devicePins)
                .put("pinEntryInitiallyVisible", pinInitiallyVisible).put("pinSelectorMatches", selectorMatches)
                .put("challengeObserved", challenge)
        }
    }
    protected fun find(selector: BySelector, timeout: Long = 15000): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), timeout)) { "Missing release UI: $selector" }
    protected fun text(value: String) = find(By.text(value))
    protected fun start(report: JSONObject, phase: String) {
        val started = SystemClock.elapsedRealtime()
        // Wait for the system's launch result before testing restored content.
        // This is a functional test, not a startup-performance acceptance gate.
        val result = device.executeShellCommand("am start -W -n $app/com.xallor.app.MainActivity")
        val launch=JSONObject().put("systemResult", result)
            .put("elapsedMillis", SystemClock.elapsedRealtime() - started)
            .put("pid", device.executeShellCommand("pidof $app").trim())
        if(result.contains("Status: timeout")) {
            // Android's shell wait can time out while ActivityTaskManager is
            // still completing the same launch. Observe the existing PID and
            // foreground package for a bounded diagnostic grace interval; do
            // not relaunch, alter the product timeout, or accept a stale PID.
            val originalPid=launch.optString("pid");val deadline=SystemClock.elapsedRealtime()+5000
            var resumed=false
            while(SystemClock.elapsedRealtime()<deadline) {
                val pid=device.executeShellCommand("pidof $app").trim()
                val current=device.currentPackageName
                if(pid.isNotEmpty() && current==app) { resumed=true;launch.put("postTimeoutObserved",true).put("postTimeoutPid",pid).put("postTimeoutPackage",current);break }
                SystemClock.sleep(100)
            }
            assertTrue("System launch timed out and no same-launch foreground Activity was observed: $result",resumed)
        } else assertTrue("System did not report a successful launch: $result", result.contains("Status: ok"))
        report.put(phase,launch)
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
        // Off-screen Compose editors are absent from the UiAutomator tree until scrolled.
        // SMTP/code delivery also recomposes and can invalidate UiObject2 mid-walk.
        repeat(4) { attempt ->
            try {
                if (device.findObject(By.desc(label)) == null) {
                    runCatching {
                        UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().description(label))
                    }
                    repeat(4) {
                        if (device.findObject(By.desc(label)) != null) return@repeat
                        device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                            device.displayWidth / 2, device.displayHeight / 3, 15)
                    }
                }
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
            } catch (stale: StaleObjectException) {
                if (attempt == 3) throw stale
                SystemClock.sleep(150)
            }
        }
    }
    protected fun appLockSwitch(): UiObject2 {
        var node: UiObject2? = null
        repeat(6) {
            node = device.findObject(By.pkg(app).desc("应用锁"))
            if (node != null) return@repeat
            device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                device.displayWidth / 2, device.displayHeight / 3, 15)
            device.waitForIdle(); SystemClock.sleep(150)
        }
        var checked = requireNotNull(node) { "Missing release UI: application lock" }
        while (!checked.isCheckable) checked = requireNotNull(checked.parent) { "No checkable app-lock control" }
        return checked
    }
    protected fun dismissKeyboard() {
        val ime = device.executeShellCommand("settings get secure default_input_method").trim().substringBefore('/')
        assertTrue("Expected a configured system IME", ime.contains('.'))
        val visible=device.wait(Until.hasObject(By.pkg(ime)), 5000)
        if(!visible) {
            // System-service metadata only: never persist editor text, extras,
            // surrounding text, clipboard contents, dumps or app-private files.
            val dump=device.executeShellCommand("dumpsys input_method")
            val flags=JSONObject()
            Regex("\\b(mInputShown|mShowInputRequested|mInputViewStarted|mWindowVisible|mDecorViewVisible|mViewsCreated|mWindowCreated|mShowRequested|mShowExplicitlyRequested|mShowForced|mIsInteractive|mAccessibilityRequestingNoSoftKeyboard|mHaveConnection|mBoundToMethod)=(true|false)\\b")
                .findAll(dump).forEach {flags.put(it.groupValues[1],it.groupValues[2].toBoolean())}
            val names=Regex("\\b(mCurMethodId|mSelectedMethodId)=([A-Za-z0-9_.$/]+)").findAll(dump)
                .associate {it.groupValues[1] to it.groupValues[2]}
            val preference=device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim()
            val editors=device.findObjects(By.pkg(app).clazz("android.widget.EditText"))
            val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
            val windows=org.json.JSONArray()
            automation.windows.take(32).forEach {window ->
                val bounds=android.graphics.Rect();window.getBoundsInScreen(bounds)
                val root=window.root
                windows.put(JSONObject().put("type",window.type).put("layer",window.layer)
                    .put("bounds",bounds.toShortString()).put("rootPresent",root!=null)
                    .put("package",root?.packageName?.toString() ?: "unavailable"))
            }
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val configuration=context.resources.configuration
            check(context.packageName=="com.xallor.device.tests")
            val directory=context.filesDir.resolve("test-evidence").apply {check(isDirectory || mkdirs())}
            directory.resolve("ime-precondition.json").writeText(JSONObject().put("api",android.os.Build.VERSION.SDK_INT)
                .put("observedAfterOriginalFiveSecondWait",true).put("imePackage",if(ime.matches(Regex("[A-Za-z0-9_.]+"))) ime else "invalid")
                .put("systemFlags",flags).put("methodIds",JSONObject(names)).put("focusedEditors",editors.count {it.isFocused})
                .put("windows",windows).put("automationFlags",automation.serviceInfo.flags)
                .put("keyboard",configuration.keyboard).put("hardKeyboardHidden",configuration.hardKeyboardHidden)
                .put("keyboardHidden",configuration.keyboardHidden).put("smallestWidthDp",configuration.smallestScreenWidthDp)
                .put("imePackageNodesAtSample",device.findObjects(By.pkg(ime)).size)
                .put("hardwareImePreference",if(preference in setOf("0","1","null")) preference else "unknown")
                .put("contentsRecorded",false).put("atUptimeMillis",SystemClock.elapsedRealtime()).toString())
        }
        assertTrue("Editor must open the actual IME before Back",visible)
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
