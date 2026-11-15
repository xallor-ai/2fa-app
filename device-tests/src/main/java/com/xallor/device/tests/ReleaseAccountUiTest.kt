package com.xallor.device.tests

import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real UI, production server and SMTP bridge. No product-private file access. */
@RunWith(AndroidJUnit4::class)
class ReleaseAccountUiTest:ReleaseUiDriver() {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val buttonTargets=JSONArray()
    private fun privateJson(file:File,limit:Long):JSONObject {
        check(file.isFile && file.length() in 1..limit) {"Missing or oversized private fixture input"}
        return try {JSONObject(file.readText())} catch (_:Exception) {error("Invalid private fixture input")}
    }
    private fun button(label:String) {
        repeat(7) {
            val texts=device.findObjects(By.pkg(app).text(label))
            val targets=texts.mapNotNull { text ->
                var node:UiObject2?=text
                while(node!=null) {
                    if(node.isClickable && node.isEnabled && node.visibleBounds.height()>0) return@mapNotNull node
                    node=node.parent
                }
                null
            }.distinctBy {it.visibleBounds.toString()}
            buttonTargets.put(JSONObject().put("publicLabel",label).put("textMatches",texts.size).put("actionTargets",targets.size))
            File(context.filesDir,"test-evidence").apply {mkdirs()}.resolve("account-button-targets.json").writeText(buttonTargets.toString(2))
            check(targets.size<=1) {"Ambiguous public account action"}
            if(targets.size==1) {targets.single().click();return}
            device.swipe(device.displayWidth/2,device.displayHeight*4/5,device.displayWidth/2,device.displayHeight/3,15)
        }
        error("Missing public account action: $label")
    }
    private fun syncChecked():Boolean {
        var node=find(By.pkg(app).desc("账号同步"))
        while(!node.isCheckable) node=checkNotNull(node.parent)
        return node.isChecked
    }
    private fun receiveCode(caseId:String,email:String):String {
        val dir=File(context.filesDir,"account-bridge/$caseId").apply {mkdirs()}
        val temporary=File(dir,"request.json.tmp")
        temporary.writeText(JSONObject().put("caseId",caseId).put("sequence",1).put("email",email).put("purpose","REGISTER").toString())
        check(temporary.renameTo(File(dir,"request.json")))
        button("获取验证码")
        val response=File(dir,"response.json");val deadline=SystemClock.elapsedRealtime()+30000
        while(!response.isFile && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
        check(response.isFile) {"Actual SMTP bridge did not deliver a response"}
        val data=privateJson(response,2048);check(data.getInt("version")==1 && data.getString("caseId")==caseId && data.getInt("sequence")==1)
        check(data.getString("email")==email && data.getString("purpose")=="REGISTER")
        val code=data.getString("code");check(code.matches(Regex("[0-9]{6}")))
        check(response.delete());check(File(dir,"request.json").delete());return code
    }
    @Test fun configuredReleaseRegistersSyncsColdStartsAndPasswordLogsIn() {
        assertEquals("com.xallor.device.tests",context.packageName)
        val info=context.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val input=File(context.filesDir,"account-bridge/config.json")
        val config=privateJson(input,4096);val caseId=config.getString("caseId");require(caseId.matches(Regex("[0-9a-f]{32}")))
        val email=config.getString("email");require(email=="$caseId@xallor.test")
        val password=config.getString("password");val nickname="Release account"
        val report=JSONObject().put("passed",false).put("scope","Configured R8 account UI and real SMTP/cloud; app lock OFF")
            .put("caseId",caseId).put("driverUid",Process.myUid()).put("appUid",info.uid).put("appDebuggable",false)
            .put("productPrivateFilesRead",false).put("productionDebugHooksUsed",false).put("credentialsRecorded",false)
        val output=File(context.filesDir,"test-evidence").apply {mkdirs()}
        val settings=Configurator.getInstance();val oldIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        var phase="prepare"
        try {
            start(report,"initialLaunch");text("设置").click();assertTrue(appLockSwitch().isChecked);appLockSwitch().click()
            val deadline=SystemClock.elapsedRealtime()+15000
            while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
            assertFalse(appLockSwitch().isChecked);text("令牌").click()
            find(By.desc("添加令牌")).click();text("手动输入").click()
            fill("服务名称","Release Network");fill("账号名称","release-network-user");fill("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            dismissKeyboard();scrollTo("保存令牌").click();text("release-network-user");assertCurrentCode()
            phase="registration";text("设置").click();button("登录/注册");button("创建账号")
            fill("昵称",nickname);fill("邮箱",email);dismissKeyboard()
            val code=receiveCode(caseId,email);fill("验证码",code);fill("密码",password);dismissKeyboard()
            assertTrue(syncChecked());button("创建账号")
            find(By.pkg(app).text("复制恢复密钥"),60000);button("完成")
            find(By.pkg(app).text(nickname),60000);find(By.pkg(app).text("已同步"),60000);assertTrue(syncChecked())
            report.put("registeredWithActualSmtp",true).put("defaultSyncEnabled",true)
            phase="cloud-copy";scrollTo("云端副本").click()
            find(By.pkg(app).text("Release Network"),30000);text("release-network-user");report.put("realCloudRowReadBack",true)
            find(By.pkg(app).desc("返回")).click();find(By.pkg(app).desc("返回")).click();text("令牌").click();assertCurrentCode()
            phase="cold-account";val firstPid=device.executeShellCommand("pidof $app").trim();device.executeShellCommand("am force-stop $app")
            check(device.executeShellCommand("pidof $app").trim().isEmpty());start(report,"coldLaunch")
            val secondPid=device.executeShellCommand("pidof $app").trim();assertNotEquals(firstPid,secondPid)
            text("release-network-user");assertCurrentCode();text("设置").click();find(By.pkg(app).text(nickname),60000).click()
            find(By.pkg(app).text("已同步"),60000);report.put("coldAccountAndOtpPersisted",true).put("firstPid",firstPid).put("secondPid",secondPid)
            phase="password-login";button("退出登录");button("登录/注册")
            fill("邮箱",email);fill("密码",password);dismissKeyboard();button("登录")
            find(By.pkg(app).text(nickname),60000);find(By.pkg(app).text("已同步"),60000)
            report.put("passwordLoginAndSyncVerified",true).put("appLock",false).put("passed",true)
        } finally {
            report.put("phase",phase);File(output,"release-account-ui.json").writeText(report.toString(2))
            val labels=listOf("复制恢复密钥","完成","创建账号","账号","已同步","邮箱、密码或验证码不正确，或登录已过期",
                "该邮箱已注册，请登录","操作较频繁，请稍后再试","暂时无法连接，请检查网络","账号服务暂不可用，请重试",
                "请先获取此邮箱的验证码","密码需至少 12 个字符，最多 1024 个字符","操作未完成，请检查输入或重新验证；本地令牌保持不变")
            val status=JSONObject()
            labels.forEach {status.put(it,device.hasObject(By.pkg(app).text(it)))}
            status.put("progressBar",device.hasObject(By.pkg(app).clazz("android.widget.ProgressBar")))
            File(output,"account-public-status.json").writeText(status.toString(2))
            // Recovery material can be visible on a failure. Do not dump screens or UI text.
            settings.waitForIdleTimeout=oldIdle;input.delete()
        }
    }
}
