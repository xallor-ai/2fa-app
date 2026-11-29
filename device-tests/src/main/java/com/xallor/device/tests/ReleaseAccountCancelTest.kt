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
import java.util.regex.Pattern
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Real upstream replies gated by host; normal App UI controls the cancellation. */
@RunWith(AndroidJUnit4::class)
class ReleaseAccountCancelTest:ReleaseAccountCredentialDriver() {
    private lateinit var signals:File
    private lateinit var caseId:String
    private lateinit var mode:String
    private fun emit(sequence:Int,event:String) {
        val temporary=File(signals,"event.json.tmp")
        temporary.writeText(JSONObject().put("version",1).put("caseId",caseId).put("mode",mode).put("sequence",sequence).put("event",event).toString())
        check(temporary.renameTo(File(signals,"event.json")))
    }
    private fun await(event:String,sequence:Int) {
        val file=File(signals,"$event.json");val deadline=SystemClock.elapsedRealtime()+30000
        while(!file.isFile && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50)
        check(file.isFile) {"Cancellation host signal did not arrive"}
        val reply=fixtureJson(file,2048)
        check(reply.opt("version") is Int && reply.optInt("version")==1 && reply.optString("caseId")==caseId && reply.optString("mode")==mode && reply.opt("sequence") is Int && reply.optInt("sequence")==sequence && reply.optString("event")==event) {"Invalid cancellation host signal"}
        check(file.delete())
    }
    private fun emptyTokens() {text("暂无令牌");assertFalse(device.hasObject(By.pkg(app).text("release-network-user")));assertFalse(device.hasObject(By.pkg(app).text("release-other-user")))}
    private fun closed() {
        for(label in listOf("release-network-user","release-other-user","local-offline-alias","Release account","Release other")) assertFalse(device.hasObject(By.pkg(app).text(label)))
        assertFalse(device.hasObject(By.pkg(app).desc("搜索账号")))
        assertFalse(device.hasObject(By.pkg(app).text(Pattern.compile("[0-9]{3} [0-9]{3}"))))
        assertFalse(device.hasObject(By.pkg(app).textContains("otpauth://")))
    }
    private fun login(email:String,password:String) {fill("邮箱",email);fill("密码",password);dismissKeyboard();button("登录")}
    private fun accountReady(nickname:String) {find(By.pkg(app).text(nickname),60000);find(By.pkg(app).text("已同步"),60000);assertTrue(syncChecked())}
    private fun goHome() {find(By.pkg(app).desc("返回")).click();text("令牌").click()}
    private fun signedOut() {find(By.pkg(app).text("未登录"));assertFalse(device.hasObject(By.pkg(app).text("Release account")));assertFalse(device.hasObject(By.pkg(app).text("云端副本")))}
    private fun assertOtherOtp() {
        val deadline=SystemClock.elapsedRealtime()+1500
        do {
        val before=System.currentTimeMillis()/1000
        val visible=find(By.pkg(app).text(Pattern.compile("[0-9]{3} [0-9]{3}"))).text.replace(" ","")
        val after=System.currentTimeMillis()/1000
        val matches=(before..after).any {epoch ->
            val mac=Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec("12345678901234567890123456789012".toByteArray(Charsets.US_ASCII),"HmacSHA1"))
            val digest=mac.doFinal(ByteBuffer.allocate(8).putLong(epoch/30).array());val offset=digest.last().toInt() and 15
            val number=((digest[offset].toInt() and 127) shl 24) or ((digest[offset+1].toInt() and 255) shl 16) or ((digest[offset+2].toInt() and 255) shl 8) or (digest[offset+3].toInt() and 255)
            (number%1000000).toString().padStart(6,'0')==visible
        }
        if(matches) return
        SystemClock.sleep(50)
        } while(SystemClock.elapsedRealtime()<deadline)
        error("Second account OTP differs from its independent distinct seed")
    }
    @Test fun realReplyCannotRestoreCancelledOrPreviousIdentity() {
        check(fixtureContext.packageName=="com.xallor.device.tests")
        val info=fixtureContext.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val input=File(fixtureContext.filesDir,"account-bridge/config.json");val config=fixtureJson(input,4096)
        caseId=config.optString("caseId");mode=config.optString("cancelMode")
        require(caseId.matches(Regex("[0-9a-f]{32}")) && mode in setOf("back","switch","logout-off","home-locked"))
        val email=config.optString("email");require(email=="$caseId@xallor.test")
        val password=config.optString("password");val otherEmail=config.optString("otherEmail");val otherPassword=config.optString("otherPassword")
        require(otherEmail.matches(Regex("[0-9a-f]{32}@xallor.test")) && otherEmail!=email)
        signals=File(fixtureContext.filesDir,"account-bridge/$caseId/cancel/$mode").apply {mkdirs()}
        val output=File(fixtureContext.filesDir,"test-evidence").apply {mkdirs()}.resolve("release-account-cancel-$mode.json")
        val report=JSONObject().put("passed",false).put("caseId",caseId).put("mode",mode).put("driverUid",Process.myUid()).put("appUid",info.uid)
            .put("appDebuggable",false).put("productPrivateFilesRead",false).put("productionDebugHooksUsed",false).put("credentialsRecorded",false)
        fun phase(value:String) {report.put("phase",value);output.writeText(report.toString(2))}
        val settings=Configurator.getInstance();val oldIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        try {
            phase("prepare");start(report,"initialLaunch");emptyTokens();report.put("freshLocalTokensEmpty",true)
            text("设置").click();signedOut();assertTrue(appLockSwitch().isChecked);appLockSwitch().click()
            val deadline=SystemClock.elapsedRealtime()+15000
            while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
            assertFalse(appLockSwitch().isChecked)
            if(mode=="home-locked") {
                phase("settings-pin");createSystemPin();report.put("pinCreatedThroughSettings",true);start(report,"afterPinSetup")
                find(By.pkg(app).text("设置"));appLockSwitch().click();systemPin();assertTrue(appLockSwitch().isChecked)
                report.put("appLockEnabledThroughUi",true)
            }
            button("登录/注册")
            if(mode=="logout-off") {
                phase("prepare-offline");login(email,password);accountReady("Release account")
                var sync=find(By.pkg(app).desc("账号同步"));while(!sync.isCheckable) sync=checkNotNull(sync.parent)
                sync.click();find(By.pkg(app).text("已关闭"));assertFalse(syncChecked())
                goHome();text("Release Network").click();fill("账号名称","local-offline-alias");dismissKeyboard();button("保存更改")
                text("local-offline-alias");assertCurrentCode();text("设置").click();button("Release account");assertFalse(syncChecked())
                report.put("syncOffAndLocalEditPrepared",true)
            } else {fill("邮箱",email);fill("密码",password);dismissKeyboard()}
            phase("ready");emit(1,"ready");await("armed",1)
            if(mode=="logout-off") button("云端副本") else button("登录")
            await("held",1);report.put("heldUpstreamAcknowledged",true);phase("held")
            if(mode=="home-locked") {
                device.pressHome();find(By.pkg("com.android.launcher3"),5000)
                report.put("homeLauncherVisibleBeforeRelease",true)
            } else {
                find(By.pkg(app).desc("返回")).click()
                if(mode=="switch") {
                    signedOut();button("登录/注册");login(otherEmail,otherPassword);accountReady("Release other")
                    goHome();text("release-other-user");assertFalse(device.hasObject(By.pkg(app).text("release-network-user")));assertOtherOtp()
                    text("设置").click();button("Release other");accountReady("Release other")
                    report.put("newIdentityDataAndOtpBeforeRelease",true)
                    report.put("newIdentityCommittedBeforeRelease",true)
                } else if(mode=="logout-off") {
                    // Busy Back cancels the held cloud call and reloads session asynchronously;
                    // wait for the settings nickname before opening account details to log out.
                    find(By.pkg(app).text("Release account"),60000)
                    button("Release account");button("退出登录");signedOut()
                } else signedOut()
            }
            report.put("actionCompletedBeforeRelease",true);phase("acted");emit(2,"acted");await("released",2)
            report.put("releaseAcknowledged",true);phase("after-release")
            if(mode=="home-locked") {
                start(report,"lockedReturn");rejectWrongAndCancel {closed()};report.put("wrongAndCancelledPinDenied",true)
                text("解锁").click();systemPin();emptyTokens();text("设置").click();signedOut();text("令牌").click();emptyTokens()
                report.put("protectedReturnStayedSignedOut",true)
            } else {
                val stable=SystemClock.elapsedRealtime()+3000
                while(SystemClock.elapsedRealtime()<stable) {
                    if(mode=="switch") {assertTrue(device.hasObject(By.pkg(app).text("Release other")));assertFalse(device.hasObject(By.pkg(app).text("Release account")))}
                    else signedOut()
                    SystemClock.sleep(100)
                }
                report.put("postReleaseStateStable",true)
                if(mode=="switch") {goHome();text("release-other-user");assertFalse(device.hasObject(By.pkg(app).text("release-network-user")));assertOtherOtp()}
                else {text("令牌").click();if(mode=="logout-off") {text("local-offline-alias");assertCurrentCode()} else emptyTokens()}
            }
            phase("cold");val first=device.executeShellCommand("pidof $app").trim();device.executeShellCommand("am force-stop $app")
            check(device.executeShellCommand("pidof $app").trim().isEmpty());start(report,"coldLaunch")
            val second=device.executeShellCommand("pidof $app").trim();assertNotEquals(first,second)
            if(mode=="home-locked") {find(pinSelector,20000);closed();report.put("coldBlockedBeforePin",true);systemPin();emptyTokens()}
            when(mode) {
                "switch" -> {text("release-other-user");assertFalse(device.hasObject(By.pkg(app).text("release-network-user")));assertOtherOtp();text("设置").click();button("Release other");accountReady("Release other");report.put("newIdentityColdPersisted",true)}
                "logout-off" -> {text("local-offline-alias");assertCurrentCode();text("设置").click();signedOut();button("登录/注册");assertFalse(syncChecked());report.put("logoutLocalEditAndSyncOffColdPersisted",true)}
                else -> {emptyTokens();text("设置").click();signedOut();button("登录/注册");login(email,password);accountReady("Release account");goHome();text("release-network-user");assertCurrentCode();report.put("validRetryAndOtpVerified",true)}
            }
            report.put("firstPid",first).put("secondPid",second).put("coldStateVerified",true).put("passed",true)
        } finally {
            report.put("correctPinInputs",correctPins).put("wrongPinInputs",wrongPins).put("cancelledPinPrompts",cancelledPins)
            output.writeText(report.toString(2));settings.waitForIdleTimeout=oldIdle;input.delete()
        }
    }
}
