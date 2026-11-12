package com.xallor.device.tests

import android.app.KeyguardManager
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.io.File
import java.util.regex.Pattern
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only real UI/system credentials and a public RFC seed; production files/hooks are inaccessible. */
@RunWith(AndroidJUnit4::class)
class ReleaseAppLockTest : ReleaseUiDriver() {
    private val systemPackages = Pattern.compile("com\\.android\\.(settings|systemui)")
    private val pinSelector = By.pkg(systemPackages).clazz("android.widget.EditText")
    private var pins = 0
    private fun pin() {
        find(pinSelector,20000).text = "123456"; device.pressEnter(); pins++
        assertTrue("System PIN did not complete",device.wait(Until.gone(pinSelector),20000))
    }
    private fun cancelPin(report: JSONObject) {
        val trace=JSONArray()
        report.append("cancelActions",trace)
        find(pinSelector,20000); device.pressBack()
        trace.put("back")
        // Back can dismiss the PIN IME before it cancels the credential Activity.
        if(!device.wait(Until.gone(pinSelector),1500)) { device.pressBack();trace.put("back-after-ime") }
        val background=By.pkg("com.android.systemui").desc("Tap to cancel authentication")
        device.wait(Until.findObject(background),1500)?.let { it.click();trace.put("system-prompt-cancel") }
        assertTrue(device.wait(Until.gone(pinSelector),20000))
        assertTrue(device.wait(Until.gone(background),5000))
        device.wait(Until.findObject(By.pkg(app).text("知道了")),1000)?.click()
    }
    private fun assertSensitiveSurfaceClosed() {
        assertFalse(device.hasObject(By.pkg(app).desc("搜索账号")))
        assertFalse(device.hasObject(By.pkg(app).text("release-protected-user")))
        assertFalse(device.hasObject(By.pkg(app).text("release-protected-alias")))
        assertFalse(device.hasObject(By.pkg(app).text(Pattern.compile("[0-9]{3} [0-9]{3}"))))
        assertFalse(device.hasObject(By.pkg(app).desc("账号迁移二维码")))
        assertFalse(device.hasObject(By.pkg(app).textContains("otpauth://")))
    }

    @Test fun protectedMinifiedReleaseRejectsWrongAndCancelledPinAndReopensInNewProcess() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.xallor.device.tests",context.packageName)
        val info=context.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid)
        assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        assertEquals(0,info.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0,info.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
        assertTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        val evidence=File(context.filesDir,"test-evidence").apply { mkdirs() }
        val report=JSONObject().put("proofVersion",1).put("scenario","release-app-lock").put("passed",false)
            .put("driverUid",Process.myUid()).put("appUid",info.uid).put("appDebuggable",false)
            .put("appBackupAllowed",false).put("appCleartextAllowed",false)
            .put("privateAppFilesRead",false).put("privateVaultFilesRead",false).put("productionDebugHooksUsed",false)
        val config=Configurator.getInstance();val oldIdle=config.waitForIdleTimeout
        config.waitForIdleTimeout=100
        var phase="prepare-public-entry"
        try {
            start(report,"initialLaunch")
            text("设置").click(); assertTrue(appLockSwitch().isChecked)
            // Prepare the public entry through the same ordinary UI as the OFF smoke.
            appLockSwitch().click()
            val disabledDeadline=SystemClock.elapsedRealtime()+15000
            while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<disabledDeadline) SystemClock.sleep(100)
            assertFalse(appLockSwitch().isChecked)
            text("令牌").click();find(By.desc("添加令牌")).click();text("手动输入").click()
            fill("服务名称","Release RFC");fill("账号名称","release-protected-user")
            fill("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            dismissKeyboard();scrollTo("保存令牌").click();text("release-protected-user");assertCurrentCode()
            phase="enable-protection"
            text("设置").click();assertFalse(appLockSwitch().isChecked);appLockSwitch().click();pin()
            val enabledDeadline=SystemClock.elapsedRealtime()+15000
            while(!appLockSwitch().isChecked && SystemClock.elapsedRealtime()<enabledDeadline) SystemClock.sleep(100)
            assertTrue(appLockSwitch().isChecked)
            report.put("enabledThroughUi",true)
            text("令牌").click();text("Release RFC").click()
            fill("账号名称","release-protected-alias");dismissKeyboard();scrollTo("保存更改").click()
            text("release-protected-alias");assertCurrentCode()
            report.put("protectedEditAndOtpVerified",true)
            phase="sensitive-preview-and-home"
            text("Release RFC").click();find(By.pkg(app).desc("迁移此账号")).click()
            assertTrue(find(By.pkg(app).desc("账号迁移二维码")).visibleBounds.height()>0)
            assertTrue(find(By.pkg(app).textContains("otpauth://")).visibleBounds.height()>0)
            report.put("migrationVisibleBeforeLeave",true)
            val firstPid=device.executeShellCommand("pidof $app").trim()
            device.pressHome();start(report,"foregroundReturn")
            find(pinSelector,20000);assertSensitiveSurfaceClosed()
            phase="wrong-pin"
            find(pinSelector).text="000000";device.pressEnter()
            find(By.pkg(systemPackages).text(Pattern.compile("(?i).*(wrong|incorrect).*")),15000)
            assertSensitiveSurfaceClosed();find(pinSelector)
            report.put("wrongPinDenied",true).put("wrongPinAttempts",1)
            phase="cancelled-return"
            cancelPin(report);find(By.pkg(app).text("解锁"));assertSensitiveSurfaceClosed()
            report.put("cancelledReturnStayedLocked",true)
            text("解锁").click();pin();text("release-protected-alias");assertCurrentCode()
            assertFalse(device.hasObject(By.pkg(app).desc("账号迁移二维码")))
            assertFalse(device.hasObject(By.pkg(app).textContains("otpauth://")))
            report.put("foregroundPinReopened",true).put("migrationPreviewCleared",true)
            phase="cold-process"
            assertEquals(firstPid,device.executeShellCommand("pidof $app").trim())
            device.executeShellCommand("am force-stop $app")
            assertTrue(device.executeShellCommand("pidof $app").trim().isEmpty())
            start(report,"coldLaunch")
            val secondPid=device.executeShellCommand("pidof $app").trim()
            assertTrue(firstPid.isNotEmpty() && secondPid.isNotEmpty());assertNotEquals(firstPid,secondPid)
            find(pinSelector,20000);assertSensitiveSurfaceClosed()
            report.put("coldBlockedBeforeAuthentication",true)
            pin();text("release-protected-alias");assertCurrentCode()
            report.put("firstPid",firstPid).put("reopenedPid",secondPid).put("coldPinAndOtpVerified",true)
            phase="cancel-disable-lock"
            text("设置").click();assertTrue(appLockSwitch().isChecked);appLockSwitch().click()
            cancelPin(report);assertTrue(appLockSwitch().isChecked)
            text("令牌").click();text("release-protected-alias");assertCurrentCode()
            report.put("cancelledDisableKeptUiChecked",true)
            phase="cold-after-cancelled-disable"
            device.executeShellCommand("am force-stop $app")
            assertTrue(device.executeShellCommand("pidof $app").trim().isEmpty())
            start(report,"afterCancelledDisableCold")
            val finalPid=device.executeShellCommand("pidof $app").trim()
            assertTrue(finalPid.isNotEmpty());assertNotEquals(secondPid,finalPid);assertNotEquals(firstPid,finalPid)
            find(pinSelector,20000);assertSensitiveSurfaceClosed()
            report.put("cancelDisableColdBlocked",true)
            pin();text("release-protected-alias");assertCurrentCode()
            text("设置").click();assertTrue(appLockSwitch().isChecked)
            report.put("finalPid",finalPid).put("cancelledDisableKeptProtection",true).put("appLock",true)
                .put("cancelledPrompts",2).put("passed",true)
        } finally {
            report.put("phase",phase).put("systemPinInputs",pins)
            File(evidence,"release-app-lock.json").writeText(report.toString(2))
            try { device.dumpWindowHierarchy(File(evidence,"release-app-lock-ui.xml")) }
            finally { config.waitForIdleTimeout=oldIdle }
        }
    }
}
