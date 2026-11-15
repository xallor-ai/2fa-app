package com.xallor.device.tests

import android.app.KeyguardManager
import android.content.Intent
import android.provider.Settings
import android.os.SystemClock
import androidx.test.uiautomator.*
import java.util.regex.Pattern
import org.junit.Assert.*

/** Actual Settings enrollment/authentication. Host lease only owns cleanup. */
abstract class ReleaseAccountCredentialDriver:ReleaseAccountDriver() {
    protected val systemPackages=Pattern.compile("com\\.android\\.(settings|systemui)")
    protected val pinSelector=By.pkg(systemPackages).clazz("android.widget.EditText")
    protected var correctPins=0
    protected var wrongPins=0
    protected var cancelledPins=0
    private fun settingsTap(pattern:String) {
        find(By.pkg("com.android.settings").text(Pattern.compile(pattern,Pattern.CASE_INSENSITIVE)),15000).click()
    }
    protected fun createSystemPin() {
        assertFalse(fixtureContext.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        fixtureContext.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        settingsTap("Screen lock");settingsTap("PIN")
        val editor=By.pkg("com.android.settings").clazz("android.widget.EditText")
        find(editor).text="123456";settingsTap("Next|Continue")
        val deadline=SystemClock.elapsedRealtime()+15000
        while(SystemClock.elapsedRealtime()<deadline && device.findObject(editor)?.text?.isEmpty()!=true) SystemClock.sleep(100)
        find(editor).text="123456";settingsTap("Confirm");settingsTap("Done")
        assertTrue(fixtureContext.getSystemService(KeyguardManager::class.java).isDeviceSecure)
    }
    protected fun systemPin() {
        find(pinSelector,20000).text="123456";device.pressEnter();correctPins++
        assertTrue("System PIN did not finish",device.wait(Until.gone(pinSelector),20000))
    }
    protected fun rejectWrongAndCancel(closed:()->Unit) {
        find(pinSelector,20000);closed();find(pinSelector).text="000000";device.pressEnter();wrongPins++
        find(By.pkg(systemPackages).text(Pattern.compile("(?i).*(wrong|incorrect).*")),15000);closed()
        find(pinSelector);device.pressBack()
        if(!device.wait(Until.gone(pinSelector),1500)) device.pressBack()
        val cancel=By.pkg("com.android.systemui").desc("Tap to cancel authentication")
        device.wait(Until.findObject(cancel),1500)?.click()
        assertTrue(device.wait(Until.gone(pinSelector),20000));assertTrue(device.wait(Until.gone(cancel),5000))
        device.wait(Until.findObject(By.pkg(app).text("知道了")),1000)?.click()
        cancelledPins++;find(By.pkg(app).text("解锁"));closed()
    }
}
