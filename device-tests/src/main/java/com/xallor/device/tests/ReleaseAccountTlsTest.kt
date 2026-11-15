package com.xallor.device.tests

import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** UI observation only. Host independently requires TLS alerts and zero forwarding. */
@RunWith(AndroidJUnit4::class)
class ReleaseAccountTlsTest:ReleaseAccountDriver() {
    private fun emptyTokens() {
        text("暂无令牌");assertFalse(device.hasObject(By.pkg(app).text("release-network-user")))
    }
    @Test fun certificateControlAndFreshProcessState() {
        check(fixtureContext.packageName=="com.xallor.device.tests")
        val info=fixtureContext.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val input=File(fixtureContext.filesDir,"account-bridge/config.json");val config=fixtureJson(input,4096)
        val caseId=config.optString("caseId");require(caseId.matches(Regex("[0-9a-f]{32}")))
        val email=config.optString("email");require(email=="$caseId@xallor.test")
        val password=config.optString("password");val mode=config.optString("tlsMode")
        require(mode in setOf("wrong-san","untrusted","valid-retry"))
        val report=JSONObject().put("passed",false).put("caseId",caseId).put("tlsMode",mode)
            .put("driverUid",Process.myUid()).put("appUid",info.uid).put("appDebuggable",false)
            .put("productPrivateFilesRead",false).put("productionDebugHooksUsed",false).put("credentialsRecorded",false)
        val settings=Configurator.getInstance();val oldIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        var phase="initial-empty"
        try {
            start(report,"initialLaunch");emptyTokens();report.put("initialLocalTokensEmpty",true)
            val first=device.executeShellCommand("pidof $app").trim()
            text("设置").click();text("未登录")
            if(appLockSwitch().isChecked) {
                appLockSwitch().click();val deadline=SystemClock.elapsedRealtime()+15000
                while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
            }
            assertFalse(appLockSwitch().isChecked);button("登录/注册")
            phase="login";fill("邮箱",email);fill("密码",password);dismissKeyboard();button("登录")
            if(mode=="valid-retry") {
                find(By.pkg(app).text("Release account"),60000);find(By.pkg(app).text("已同步"),60000);assertTrue(syncChecked())
                find(By.pkg(app).desc("返回")).click();text("令牌").click();text("release-network-user");assertCurrentCode()
                report.put("validLoginAndRestoredOtp",true).put("syncEnabled",true)
            } else {
                find(By.pkg(app).text("暂时无法连接，请检查网络"),60000)
                report.put("networkFailureVisible",true)
                find(By.pkg(app).desc("返回")).click();text("未登录");text("令牌").click();emptyTokens()
                report.put("failedLoginKeptEmptyAndSignedOut",true)
            }
            phase="cold";device.executeShellCommand("am force-stop $app")
            check(device.executeShellCommand("pidof $app").trim().isEmpty());start(report,"coldLaunch")
            val second=device.executeShellCommand("pidof $app").trim();assertNotEquals(first,second)
            if(mode=="valid-retry") {
                text("release-network-user");assertCurrentCode();text("设置").click();button("Release account")
                find(By.pkg(app).text("已同步"),60000);assertTrue(syncChecked())
            } else {emptyTokens();text("设置").click();text("未登录")}
            report.put("firstPid",first).put("secondPid",second).put("coldStateVerified",true).put("passed",true)
        } finally {
            report.put("phase",phase)
            File(fixtureContext.filesDir,"test-evidence").apply {mkdirs()}.resolve("release-product-tls-$mode.json").writeText(report.toString(2))
            settings.waitForIdleTimeout=oldIdle;input.delete()
        }
    }
}
