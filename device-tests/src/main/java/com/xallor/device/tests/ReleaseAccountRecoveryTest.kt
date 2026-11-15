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

/** Host uninstalls/reinstalls only its owned product. No old local vault survives. */
@RunWith(AndroidJUnit4::class)
class ReleaseAccountRecoveryTest:ReleaseAccountDriver() {
    private fun emptyTokens() {
        find(By.pkg(app).text("暂无令牌"))
        assertFalse(device.hasObject(By.pkg(app).text("release-network-user")))
        assertFalse(device.hasObject(By.pkg(app).text("Release Network")))
    }
    private fun returnToEmptyAndUnlock() {
        find(By.pkg(app).desc("返回")).click();text("令牌").click();emptyTokens()
        text("设置").click();button("Release account");find(By.pkg(app).text("解锁云端数据"))
    }
    @Test fun freshInstallationRestoresActualCloudAndColdOtp() {
        check(fixtureContext.packageName=="com.xallor.device.tests")
        val info=fixtureContext.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val input=File(fixtureContext.filesDir,"account-bridge/config.json")
        val config=fixtureJson(input,4096);val caseId=config.optString("caseId")
        require(caseId.matches(Regex("[0-9a-f]{32}")))
        val email=config.optString("email");require(email=="$caseId@xallor.test")
        val password=config.optString("password");val mode=config.optString("recoveryMode")
        require(mode in setOf("password","email-password","email-recovery"))
        val report=JSONObject().put("passed",false).put("caseId",caseId).put("mode",mode)
            .put("scope","Fresh owned product installation; real cloud restore and different-PID OTP; app lock OFF")
            .put("driverUid",Process.myUid()).put("appUid",info.uid).put("appDebuggable",false)
            .put("productPrivateFilesRead",false).put("productionDebugHooksUsed",false).put("credentialsRecorded",false)
        val settings=Configurator.getInstance();val oldIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        var phase="fresh-empty"
        try {
            start(report,"freshLaunch");emptyTokens();report.put("freshLocalTokensEmpty",true)
            text("设置").click();text("未登录");assertTrue(appLockSwitch().isChecked);appLockSwitch().click()
            val deadline=SystemClock.elapsedRealtime()+15000
            while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
            assertFalse(appLockSwitch().isChecked);button("登录/注册")
            phase="login";fill("邮箱",email)
            if(mode=="password") {
                fill("密码","wrong-public-restoration-password");dismissKeyboard();button("登录")
                find(By.pkg(app).text("邮箱、密码或验证码不正确，或登录已过期"),60000)
                report.put("wrongPasswordRejected",true)
                fill("密码",password);dismissKeyboard();button("登录")
            } else {
                dismissKeyboard();button("验证码登录")
                val sequence=config.optInt("mailSequence");require(sequence in 2..3)
                val code=receiveCode(caseId,email,sequence,"LOGIN")
                val wrong=(if(code[0]=='0') "1" else "0")+code.substring(1)
                fill("验证码",wrong);dismissKeyboard();button("登录")
                find(By.pkg(app).text("邮箱、密码或验证码不正确，或登录已过期"),60000)
                report.put("wrongEmailCodeRejected",true)
                fill("验证码",code);dismissKeyboard();button("登录")
                find(By.pkg(app).text("登录已完成。使用密码或恢复密钥解开云端数据。"),60000)
                returnToEmptyAndUnlock();report.put("emailIdentityAloneKeptTokensEmpty",true)
                val keyFile=File(fixtureContext.filesDir,"account-bridge/$caseId/recovery.json")
                val key=if(mode=="email-recovery") {
                    val saved=fixtureJson(keyFile,2048);check(saved.optString("caseId")==caseId)
                    saved.optString("recovery").also {check(it.matches(Regex("xrk1_[A-Za-z0-9_-]{43}")))}
                } else password
                if(mode=="email-recovery") button("使用恢复密钥")
                val label=if(mode=="email-recovery") "恢复密钥" else "密码"
                val wrongKey=if(mode=="email-recovery") "xrk1_"+"A".repeat(43) else "wrong-public-unlock-password"
                fill(label,wrongKey);dismissKeyboard();button("解锁数据")
                find(By.pkg(app).text("操作未完成，请检查输入或重新验证；本地令牌保持不变"),60000)
                returnToEmptyAndUnlock()
                // Re-entering the screen resets the public password/recovery toggle.
                if(mode=="email-recovery") button("使用恢复密钥")
                report.put("wrongUnlockKeptTokensEmpty",true)
                fill(label,key);dismissKeyboard();button("解锁数据")
            }
            phase="restored";find(By.pkg(app).text("Release account"),60000);find(By.pkg(app).text("已同步"),60000)
            assertTrue(syncChecked());report.put("syncEnabledAfterRecovery",true)
            find(By.pkg(app).desc("返回")).click();text("令牌").click();text("release-network-user");assertCurrentCode()
            report.put("cloudTokenAndIndependentOtpRestored",true)
            phase="cold";val first=device.executeShellCommand("pidof $app").trim()
            device.executeShellCommand("am force-stop $app");check(device.executeShellCommand("pidof $app").trim().isEmpty())
            start(report,"coldLaunch");val second=device.executeShellCommand("pidof $app").trim();assertNotEquals(first,second)
            text("release-network-user");assertCurrentCode();text("设置").click();button("Release account")
            find(By.pkg(app).text("已同步"),60000);assertTrue(syncChecked())
            report.put("firstPid",first).put("secondPid",second).put("coldAccountAndOtpPersisted",true).put("appLock",false).put("passed",true)
        } finally {
            report.put("phase",phase)
            File(fixtureContext.filesDir,"test-evidence").apply {mkdirs()}.resolve("release-account-recovery-$mode.json").writeText(report.toString(2))
            settings.waitForIdleTimeout=oldIdle;input.delete()
            if(mode=="email-recovery") File(fixtureContext.filesDir,"account-bridge/$caseId/recovery.json").delete()
            // No screenshot, full hierarchy, clipboard or recovery material in evidence.
        }
    }
}
