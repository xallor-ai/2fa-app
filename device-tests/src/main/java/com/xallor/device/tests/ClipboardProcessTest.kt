package com.xallor.device.tests

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Separate-UID foreground reader survives producer force-stop; no app test endpoint. */
@RunWith(AndroidJUnit4::class)
class ClipboardProcessTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val app="com.xallor.app.debug"
    private val clipboard=context.getSystemService(ClipboardManager::class.java)
    private var phase="start"
    private fun find(selector:BySelector)=checkNotNull(device.wait(Until.findObject(selector),15000)) {"Missing expected public UI"}
    private fun startApp(transferAllowed:Boolean=false) {
        device.executeShellCommand("am start -W -n $app/com.xallor.app.MainActivity")
        find(By.text(if(transferAllowed) "迁移此账号" else "GitHub"))
        if(transferAllowed) SystemClock.sleep(400) // let post-resume/focus settle with this UID still foreground
    }
    private fun receive() {
        if(ClipboardReceiverActivity.focused && device.hasObject(By.text("Clipboard probe"))) return
        context.startActivity(Intent(context,ClipboardReceiverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        find(By.text("Clipboard probe"));assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)),5000))
        val deadline=SystemClock.elapsedRealtime()+5000
        while(!ClipboardReceiverActivity.focused && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(20)
        assertTrue("Receiver must own a focused window",ClipboardReceiverActivity.focused)
    }
    private fun copyUri() {
        phase="open-details";find(By.text("GitHub")).click()
        phase="open-transfer";find(By.desc("迁移此账号")).click()
        // QR generation replaces a small spinner with a 240dp image. Wait for
        // this public fixture's image before locating/clicking the URI below it.
        phase="wait-transfer-image";find(By.desc("账号迁移二维码"))
        phase="copy-uri-card"
        val selector=By.textContains("otpauth://totp/")
        repeat(4) {
            if(device.hasObject(selector)) return@repeat
            device.swipe(device.displayWidth/2,device.displayHeight*4/5,device.displayWidth/2,device.displayHeight/3,12)
            SystemClock.sleep(200)
        }
        find(selector).click()
        phase="wait-copy-confirmation"
        find(By.textContains("已复制"))
    }
    private fun isFixture():Boolean {
        assertTrue(ClipboardReceiverActivity.focused)
        val text=clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: return false
        return text.startsWith("otpauth://totp/") && text.contains("undo-user") && text.contains("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
    }
    @Test fun expiredPublicUriIsRemovedWhenNewProducerReturnsButForeignClipSurvives() {
        check(context.packageName=="com.xallor.device.tests")
        val boundary=InstrumentationRegistry.getArguments().getString("clipboardBoundary") ?: "death"
        check(boundary in setOf("death","background"))
        val driverPid=Process.myPid();val folder=context.filesDir.resolve("test-evidence").apply {mkdirs()}
        val report=JSONObject().put("passed",false).put("driverUid",Process.myUid()).put("driverPid",driverPid).put("boundary",boundary)
        var copiedLabel:String?=null
        val settings=Configurator.getInstance();val previousIdle=settings.waitForIdleTimeout;settings.waitForIdleTimeout=100
        try {
            device.executeShellCommand("am force-stop $app");startApp();copyUri();receive();assertTrue("Actual public URI was not copied",isFixture())
            val descriptor=checkNotNull(clipboard.primaryClipDescription)
            copiedLabel=descriptor.label?.toString()
            assertTrue(descriptor.extras?.getBoolean("android.content.extra.IS_SENSITIVE")==true)
            val observed=SystemClock.elapsedRealtime();val oldPid=device.executeShellCommand("pidof $app").trim()
            assertTrue(oldPid.matches(Regex("[0-9]+")));assertNotEquals(driverPid,oldPid.toInt())
            if(boundary=="death") {device.executeShellCommand("am force-stop $app");assertEquals("",device.executeShellCommand("pidof $app").trim())}
            SystemClock.sleep((observed+31000-SystemClock.elapsedRealtime()).coerceAtLeast(0))
            val retained=isFixture()
            report.put("retainedBeforeProducerReturn",retained).put("producerStopped",boundary=="death").put("oldProducerPid",oldPid)
                .put("receiverObservedPastDeadline",SystemClock.elapsedRealtime()-observed)
            if(boundary=="death") assertTrue("Platform removed/unavailable fixture; cannot attribute startup clearing to producer",retained)
            else assertTrue(retained || (!clipboard.hasPrimaryClip() && clipboard.primaryClip==null))
            phase="return-producer";startApp(boundary=="background");val newPid=device.executeShellCommand("pidof $app").trim()
            if(boundary=="death") assertNotEquals(oldPid,newPid) else assertEquals(oldPid,newPid)
            receive();val empty=!clipboard.hasPrimaryClip() && clipboard.primaryClip==null && clipboard.primaryClipDescription==null
            report.put("clearedOnProducerReturn",empty).put("newProducerPid",newPid)
            assertTrue("Expired URI survived producer restart/foreground return or was replaced without instruction",empty)
            clipboard.setPrimaryClip(ClipData.newPlainText("public receiver","foreign-public-sentinel"))
            device.executeShellCommand("am force-stop $app");startApp();receive()
            assertEquals("foreign-public-sentinel",clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(driverPid,Process.myPid())
            report.put("foreignReplacementPreserved",true).put("driverSurvived",true).put("passed",true)
        } finally {
            val completedBeforeCleanup=report.optBoolean("passed")
            if(!report.optBoolean("passed")) runCatching {device.dumpWindowHierarchy(folder.resolve("public-fixture-$boundary-ui.xml"))}
            runCatching {
                receive()
                val current=clipboard.primaryClip
                val label=current?.description?.label?.toString()
                val ownFixture=label==copiedLabel && isFixture()
                val ownSentinel=label=="public receiver" && current?.getItemAt(0)?.text?.toString()=="foreign-public-sentinel"
            if(ownFixture || ownSentinel) {
                clipboard.clearPrimaryClip();assertFalse(clipboard.hasPrimaryClip());assertNull(clipboard.primaryClip)
            }
                report.put("cleanupOnlyKnownFixture",true)
            }.onFailure {report.put("passed",false).put("cleanupErrorType",it.javaClass.simpleName)}
            folder.resolve("clipboard-process-$boundary.json").writeText(report.put("phase",phase).toString())
            settings.waitForIdleTimeout=previousIdle
            if(completedBeforeCleanup) check(!report.has("cleanupErrorType")) {"Clipboard receiver cleanup failed"}
        }
    }
}
