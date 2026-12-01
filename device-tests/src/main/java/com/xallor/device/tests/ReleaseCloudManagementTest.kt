package com.xallor.device.tests

import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Ordinary UI operations. Host independently authenticates/decrypts each checked stage. */
@RunWith(AndroidJUnit4::class)
class ReleaseCloudManagementTest:ReleaseAccountDriver() {
    private lateinit var caseId:String
    private lateinit var bridge:File
    private var sequence=0
    private val stages=JSONArray()
    private fun checked(stage:String) {
        sequence++
        val temporary=File(bridge,"event.json.tmp")
        temporary.writeText(JSONObject().put("version",1).put("caseId",caseId).put("sequence",sequence).put("stage",stage).toString())
        check(temporary.renameTo(File(bridge,"event.json")))
        val reply=File(bridge,"checked-$sequence.json");val deadline=SystemClock.elapsedRealtime()+30000
        while(!reply.isFile && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50)
        check(reply.isFile) {"Independent management stage check did not finish"}
        val result=fixtureJson(reply,2048)
        check(result.opt("version") is Int && result.optInt("version")==1 && result.optString("caseId")==caseId && result.opt("sequence") is Int && result.optInt("sequence")==sequence && result.optString("stage")==stage && result.optString("event")=="checked")
        check(reply.delete());stages.put(stage)
    }
    private fun setSync(enabled:Boolean) {
        if(syncChecked()!=enabled) {
            var node=find(By.pkg(app).desc("账号同步"));while(!node.isCheckable) node=checkNotNull(node.parent)
            node.click()
        }
        find(By.pkg(app).text(if(enabled) "已同步" else "已关闭"),60000);assertEquals(enabled,syncChecked())
    }
    private fun account() {text("设置").click();find(By.pkg(app).text("Release account"),60000);button("Release account");find(By.pkg(app).text("账号同步"))}
    private fun homeFromAccount() {find(By.pkg(app).desc("返回")).click();text("令牌").click()}
    private fun otp(account:String,seed:String) {
        while(System.currentTimeMillis()/1000%30 !in 3..26) SystemClock.sleep(50)
        var node:UiObject2?=find(By.pkg(app).text(account));var code:UiObject2?=null
        while(node!=null) {
            val matches=node.findObjects(By.text(Pattern.compile("[0-9]{3} [0-9]{3}")))
            if(matches.size==1) {code=matches.single();break}
            node=node.parent
        }
        check(code!=null) {"Public token row OTP is missing or ambiguous"}
        val before=System.currentTimeMillis()/1000;val visible=code.text.replace(" ","");val after=System.currentTimeMillis()/1000
        assertTrue("Public row OTP differs from independent computation",(before..after).any {epoch ->
            val mac=Mac.getInstance("HmacSHA1");mac.init(SecretKeySpec(seed.toByteArray(Charsets.US_ASCII),"HmacSHA1"))
            val digest=mac.doFinal(ByteBuffer.allocate(8).putLong(epoch/30).array());val offset=digest.last().toInt() and 15
            val number=((digest[offset].toInt() and 127) shl 24) or ((digest[offset+1].toInt() and 255) shl 16) or ((digest[offset+2].toInt() and 255) shl 8) or (digest[offset+3].toInt() and 255)
            visible==(number%1000000).toString().padStart(6,'0')
        })
    }
    private fun localTokens() {
        text("Release Network");text("local-offline-alias");text("Release Extra");text("release-extra-user")
        assertFalse(device.hasObject(By.pkg(app).text("Release Cloud")));assertFalse(device.hasObject(By.pkg(app).text("cloud-only-alias")))
        otp("local-offline-alias","12345678901234567890");otp("release-extra-user","12345678901234567890123456789012")
    }
    private fun chooseGroup(issuer:String, report:JSONObject) {
        val output=File(fixtureContext.filesDir,"test-evidence/release-cloud-management.json")
        fun mark(step:String) { report.put("chooseGroupStep",step);output.writeText(report.toString(2)) }
        fun clickFresh(label:String) {
            val deadline=SystemClock.elapsedRealtime()+30000
            var staleReads=0
            while(true) {
                val remaining=deadline-SystemClock.elapsedRealtime()
                check(remaining>0) { "Group navigation node did not become available" }
                try { find(By.pkg(app).text(label),remaining).click();return }
                catch(stale:StaleObjectException) {
                    // UiObject2 fails refreshing accessibility before injecting
                    // the click. Re-query that node; never repeat a returned tap.
                    staleReads++
                    report.put("groupStaleReads",report.optInt("groupStaleReads")+1)
                    output.writeText(report.toString(2))
                    if(staleReads>=3 || SystemClock.elapsedRealtime()>=deadline) throw stale
                }
            }
        }
        mark("issuer-row");clickFresh(issuer)
        mark("ungrouped-option");clickFresh("未分组")
        mark("release-option");clickFresh("Release")
        mark("save");button("保存更改")
        mark("saved-row");find(By.pkg(app).text(issuer),30000)
    }
    private fun cloudRowButton(account:String,label:String) {
        var node:UiObject2?=find(By.pkg(app).text(account))
        while(node!=null) {
            val matches=node.findObjects(By.text(label))
            if(matches.size==1) {
                var target:UiObject2?=matches.single()
                while(target!=null && !target.isClickable) target=target.parent
                check(target!=null && target.isEnabled);target.click();return
            }
            node=node.parent
        }
        error("Cloud row action missing or ambiguous")
    }
    @Test fun groupUploadOfflineCloudEditsDeletionAndClearPreserveLocalVault() {
        check(fixtureContext.packageName=="com.xallor.device.tests")
        val info=fixtureContext.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val input=File(fixtureContext.filesDir,"account-bridge/config.json");val config=fixtureJson(input,4096)
        caseId=config.optString("caseId");require(caseId.matches(Regex("[0-9a-f]{32}")))
        val email=config.optString("email");require(email=="$caseId@xallor.test");val password=config.optString("password")
        bridge=File(fixtureContext.filesDir,"account-bridge/$caseId/management").apply {mkdirs()}
        val output=File(fixtureContext.filesDir,"test-evidence").apply {mkdirs()}.resolve("release-cloud-management.json")
        val report=JSONObject().put("passed",false).put("caseId",caseId).put("driverUid",Process.myUid()).put("appUid",info.uid)
            .put("appDebuggable",false).put("productPrivateFilesRead",false).put("productionDebugHooksUsed",false).put("credentialsRecorded",false).put("appLock",false)
        val settings=Configurator.getInstance();val oldIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        fun phase(value:String) {report.put("phase",value);output.writeText(report.toString(2))}
        try {
            phase("group");start(report,"initialLaunch");text("release-network-user");text("设置").click();assertFalse(appLockSwitch().isChecked)
            button("分组管理");button("新建分组");fill("分组名称","Release");dismissKeyboard();button("保存分组")
            find(By.pkg(app).desc("编辑分组 Release"));find(By.pkg(app).desc("返回")).click();text("令牌").click();chooseGroup("Release Network",report)
            find(By.desc("添加令牌")).click();text("手动输入").click();fill("服务名称","Release Extra");fill("账号名称","release-extra-user")
            fill("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA");dismissKeyboard();button("保存令牌");text("release-extra-user");chooseGroup("Release Extra",report)
            account();setSync(true);checked("grouped");report.put("groupAndTwoCredentialsUploaded",true)
            phase("offline");setSync(false);checked("paused");homeFromAccount();text("Release Network").click();fill("账号名称","local-offline-alias");dismissKeyboard();button("保存更改")
            localTokens();account();assertFalse(syncChecked());checked("offline");report.put("syncOffLocalEditVerified",true)
            phase("cloud-edit");button("云端副本");text("2 个令牌");text("release-network-user");cloudRowButton("release-network-user","编辑")
            fill("服务名称","Release Cloud");fill("显示名称","cloud-only-alias");dismissKeyboard();button("保存更改")
            text("Release Cloud");text("cloud-only-alias");checked("edited");report.put("cloudOnlyEditVerified",true)
            phase("cloud-delete");cloudRowButton("cloud-only-alias","删除");text("1 个令牌");text("release-extra-user")
            assertFalse(device.hasObject(By.pkg(app).text("cloud-only-alias")));checked("deleted");report.put("cloudOnlyDeleteVerified",true)
            find(By.pkg(app).desc("返回")).click();homeFromAccount();localTokens();account()
            phase("reauth");button("退出登录");text("未登录");button("登录/注册");fill("邮箱",email);fill("密码","wrong-public-management-password");dismissKeyboard();button("登录")
            find(By.pkg(app).text("邮箱、密码或验证码不正确，或登录已过期"),60000)
            fill("密码",password);dismissKeyboard();button("登录");find(By.pkg(app).text("Release account"),60000);assertFalse(syncChecked())
            button("云端副本");text("1 个令牌");text("release-extra-user");checked("pre-clear");report.put("realPasswordReauthenticationVerified",true)
            phase("clear");button("清空云端副本");text("暂无云端副本");checked("cleared");report.put("cloudClearWithLocalPreservation",true)
            find(By.pkg(app).desc("返回")).click();homeFromAccount();localTokens();account();assertFalse(syncChecked())
            // Logout persists asynchronously, as in the earlier reauthentication path.
            // Observe the signed-out screen before the one login-entry click.
            phase("reset-login");button("退出登录");text("未登录");button("登录/注册");fill("邮箱",email);fill("密码",password);dismissKeyboard();button("登录")
            find(By.pkg(app).text("Release account"),60000);assertFalse(syncChecked());button("云端副本");text("暂无云端副本");checked("reset-login")
            report.put("reloginDidNotRecreateCloud",true);find(By.pkg(app).desc("返回")).click();homeFromAccount();localTokens()
            phase("cold");val first=device.executeShellCommand("pidof $app").trim();device.executeShellCommand("am force-stop $app")
            check(device.executeShellCommand("pidof $app").trim().isEmpty());start(report,"coldLaunch");val second=device.executeShellCommand("pidof $app").trim();assertNotEquals(first,second)
            localTokens();text("Release Network").click();text("Release");find(By.pkg(app).desc("返回")).click()
            text("Release Extra").click();text("Release");find(By.pkg(app).desc("返回")).click();report.put("coldBothGroupsChecked",true)
            account();assertFalse(syncChecked())
            button("云端副本");text("暂无云端副本");checked("local-cold")
            report.put("firstPid",first).put("secondPid",second).put("coldLocalGroupAndOtpPreserved",true).put("checkedStages",stages).put("passed",true)
        } finally {output.writeText(report.toString(2));settings.waitForIdleTimeout=oldIdle;input.delete()}
    }
}
