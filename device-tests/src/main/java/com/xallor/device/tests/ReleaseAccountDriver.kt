package com.xallor.device.tests

import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Separate-UID public UI and private driver bridge only. Never accesses product files. */
abstract class ReleaseAccountDriver:ReleaseUiDriver() {
    protected val fixtureContext get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val buttonTargets=JSONArray()
    protected fun fixtureJson(file:File,limit:Long):JSONObject {
        check(file.isFile && file.length() in 1..limit) {"Missing or oversized private fixture input"}
        return try {JSONObject(file.readText())} catch (_:Exception) {error("Invalid private fixture input")}
    }
    protected fun button(label:String) {
        repeat(12) {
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
            File(fixtureContext.filesDir,"test-evidence").apply {mkdirs()}.resolve("account-button-targets.json").writeText(buttonTargets.toString(2))
            check(targets.size<=1) {"Ambiguous public account action"}
            if(targets.size==1) {targets.single().click();return}
            device.swipe(device.displayWidth/2,device.displayHeight*4/5,device.displayWidth/2,device.displayHeight/3,15)
            device.waitForIdle()
            SystemClock.sleep(150)
        }
        error("Missing public account action: $label")
    }
    protected fun syncChecked():Boolean {
        var node=find(By.pkg(app).desc("账号同步"))
        while(!node.isCheckable) node=checkNotNull(node.parent)
        return node.isChecked
    }
    protected fun receiveCode(caseId:String,email:String,sequence:Int=1,purpose:String="REGISTER"):String {
        require(caseId.matches(Regex("[0-9a-f]{32}")) && email=="$caseId@xallor.test")
        require(sequence>0 && purpose in setOf("REGISTER","LOGIN"))
        val dir=File(fixtureContext.filesDir,"account-bridge/$caseId").apply {mkdirs()}
        val temporary=File(dir,"request.json.tmp")
        temporary.writeText(JSONObject().put("caseId",caseId).put("sequence",sequence).put("email",email).put("purpose",purpose).toString())
        check(temporary.renameTo(File(dir,"request.json")))
        button("获取验证码")
        val response=File(dir,"response.json");val deadline=SystemClock.elapsedRealtime()+30000
        while(!response.isFile && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(100)
        check(response.isFile) {"Actual SMTP bridge did not deliver a response"}
        val data=fixtureJson(response,2048)
        check(data.optInt("version")==1 && data.optString("caseId")==caseId && data.optInt("sequence")==sequence)
        check(data.optString("email")==email && data.optString("purpose")==purpose)
        val code=data.optString("code");check(code.matches(Regex("[0-9]{6}")))
        check(response.delete());check(File(dir,"request.json").delete());return code
    }
    protected fun captureRecoveryThroughClipboard(caseId:String) {
        button("复制恢复密钥")
        fixtureContext.startActivity(Intent(fixtureContext,ClipboardReceiverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val until=SystemClock.elapsedRealtime()+5000
        while(!ClipboardReceiverActivity.focused && SystemClock.elapsedRealtime()<until) SystemClock.sleep(20)
        check(ClipboardReceiverActivity.focused) {"Independent receiver must have window focus"}
        val clipboard=fixtureContext.getSystemService(ClipboardManager::class.java)
        val key=clipboard.primaryClip?.takeIf {it.itemCount==1}?.getItemAt(0)?.text?.toString()
        check(key!=null && key.matches(Regex("xrk1_[A-Za-z0-9_-]{43}"))) {"Invalid copied fixture recovery material"}
        val dir=File(fixtureContext.filesDir,"account-bridge/$caseId").apply {mkdirs()}
        val temporary=File(dir,"recovery.json.tmp")
        temporary.writeText(JSONObject().put("caseId",caseId).put("recovery",key).toString())
        check(temporary.renameTo(File(dir,"recovery.json")))
        clipboard.clearPrimaryClip();device.pressBack()
        check(device.wait(Until.gone(By.text("Clipboard probe")),5000))
        check(!ClipboardReceiverActivity.focused);find(By.pkg(app).text("完成"))
    }
}
