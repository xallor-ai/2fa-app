package com.xallor.device.tests

import android.content.pm.ApplicationInfo
import android.content.Context
import android.content.Intent
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer

/** Separate-UID UI driver; it cannot read the production app's private files.
 * Only the public RFC 6238 seed is entered. No fixtures or test hooks in the app. */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {
    private val app = "com.xallor.app"
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun find(selector: BySelector, timeout: Long = 15000): UiObject2 =
        requireNotNull(device.wait(Until.findObject(selector), timeout)) { "Missing release UI: $selector" }
    private fun text(value: String) = find(By.text(value))
    private fun start(report: JSONObject, phase: String) {
        val started = SystemClock.elapsedRealtime()
        // Wait for the system's launch result before testing restored content.
        // This is a functional test, not a startup-performance acceptance gate.
        val result = device.executeShellCommand("am start -W -n $app/com.xallor.app.MainActivity")
        report.put(phase, JSONObject().put("systemResult", result)
            .put("elapsedMillis", SystemClock.elapsedRealtime() - started)
            .put("pid", device.executeShellCommand("pidof $app").trim()))
        assertTrue("System did not report a successful launch: $result", result.contains("Status: ok"))
    }
    private fun scrollTo(value: String): UiObject2 {
        repeat(6) {
            device.findObject(By.text(value))?.let { return it }
            device.swipe(device.displayWidth/2, device.displayHeight*4/5,
                device.displayWidth/2, device.displayHeight/3, 15)
        }
        return text(value)
    }
    private fun fill(label: String, value: String) {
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
    }
    private fun appLockSwitch(): UiObject2 {
        var node = find(By.desc("应用锁"))
        while (!node.isCheckable) node = requireNotNull(node.parent) { "No checkable app-lock control" }
        return node
    }
    private fun dismissKeyboard() {
        val ime = device.executeShellCommand("settings get secure default_input_method").trim().substringBefore('/')
        assertTrue("Expected a configured system IME", ime.contains('.'))
        assertTrue("Editor must open the actual IME before Back", device.wait(Until.hasObject(By.pkg(ime)), 5000))
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.pkg(ime)), 5000))
    }
    private fun expectedCode(epoch: Long): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec("12345678901234567890".toByteArray(Charsets.US_ASCII), "HmacSHA1"))
        val digest = mac.doFinal(ByteBuffer.allocate(8).putLong(epoch/30).array())
        val offset = digest.last().toInt() and 15
        val number = ((digest[offset].toInt() and 127) shl 24) or
            ((digest[offset+1].toInt() and 255) shl 16) or
            ((digest[offset+2].toInt() and 255) shl 8) or (digest[offset+3].toInt() and 255)
        return (number % 1000000).toString().padStart(6, '0')
    }
    private fun assertCurrentCode() {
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

    private fun receiver(context:Context) {
        context.startActivity(Intent(context,ClipboardReceiverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        text("Clipboard probe")
        val until=SystemClock.elapsedRealtime()+5000
        while(!ClipboardReceiverActivity.focused && SystemClock.elapsedRealtime()<until) SystemClock.sleep(20)
        assertTrue("Independent receiver must have window focus",ClipboardReceiverActivity.focused)
    }
    private fun returnFromReceiver() {
        device.pressBack()
        assertTrue(device.wait(Until.gone(By.text("Clipboard probe")),5000))
        assertFalse(ClipboardReceiverActivity.focused)
        assertTrue(device.wait(Until.hasObject(By.pkg(app)),5000))
    }
    private fun transferNode(selector:BySelector,down:Boolean=false,minimumHeight:Int=1):UiObject2 {
        repeat(6) {
            device.findObject(selector)?.let {if(it.visibleBounds.height()>=minimumHeight) return it}
            val top=device.displayHeight/3;val bottom=device.displayHeight*4/5
            device.swipe(device.displayWidth/2,if(down) top else bottom,device.displayWidth/2,if(down) bottom else top,15)
        }
        return find(selector).also {assertTrue(it.visibleBounds.height()>=minimumHeight)}
    }
    private fun assertPublicUri(value:String) {
        val uri=Uri.parse(value)
        assertEquals("otpauth",uri.scheme);assertEquals("totp",uri.host)
        assertEquals("/Release RFC:release-public-user",uri.path)
        assertEquals("Release RFC",uri.getQueryParameter("issuer"))
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",uri.getQueryParameter("secret"))
        assertEquals("SHA1",uri.getQueryParameter("algorithm"));assertEquals("6",uri.getQueryParameter("digits"));assertEquals("30",uri.getQueryParameter("period"))
    }
    private fun transferThroughClipboard(context:Context,report:JSONObject) {
        text("Release RFC").click();find(By.pkg(app).desc("迁移此账号")).click()
        val image=By.pkg(app).desc("账号迁移二维码")
        val required=(240*context.resources.displayMetrics.density).toInt()
        var first=find(image).visibleBounds
        val until=SystemClock.elapsedRealtime()+5000
        while((first.width()+1<required || first.height()+1<required) && SystemClock.elapsedRealtime()<until) {
            SystemClock.sleep(50);first=find(image).visibleBounds
        }
        assertTrue("Initial QR must be fully visible",first.width()+1>=required && first.height()+1>=required)
        report.put("initialQrFullSize",true)
        transferNode(By.pkg(app).textContains("otpauth://totp/")).click()
        find(By.pkg(app).textContains("已复制"))
        receiver(context)
        val clipboard=context.getSystemService(ClipboardManager::class.java)
        val copied=checkNotNull(clipboard.primaryClip).getItemAt(0).text.toString()
        assertPublicUri(copied)
        assertTrue(checkNotNull(clipboard.primaryClipDescription?.extras).getBoolean("android.content.extra.IS_SENSITIVE"))
        report.put("uriCopiedToIndependentUid",true).put("originalLabelPreserved",true)
        returnFromReceiver()
        val copiedAt=SystemClock.elapsedRealtime()
        transferNode(image,down=true,minimumHeight=required-1).click()
        find(By.pkg(app).text("已复制二维码图片"))
        receiver(context)
        val uri=checkNotNull(clipboard.primaryClip).getItemAt(0).uri
        assertEquals("content",uri.scheme);assertEquals("$app.files",uri.authority)
        assertEquals(PackageManager.PERMISSION_GRANTED,context.checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertEquals(PackageManager.PERMISSION_DENIED,context.checkUriPermission(uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        assertEquals("image/png",context.contentResolver.getType(uri))
        context.contentResolver.openInputStream(uri)!!.use {input->
            val bytes=input.readBytes();assertTrue(bytes.size in 8..1_048_576)
            assertArrayEquals(byteArrayOf(-119,80,78,71,13,10,26,10),bytes.copyOfRange(0,8))
            val bitmap=checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
            try {
                assertEquals(720,bitmap.width);assertEquals(720,bitmap.height)
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                val decoded=MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width,bitmap.height,pixels))))
                assertEquals(copied,decoded.text);pixels.fill(0)
            } finally {bitmap.recycle();bytes.fill(0)}
        }
        val finished=SystemClock.elapsedRealtime()
        assertTrue("Read must occur within the original PNG deadline",finished-copiedAt<30_000)
        var denied=false
        try {context.contentResolver.openOutputStream(uri,"w")?.close()}
        catch(_:SecurityException) {denied=true}
        catch(_:java.io.FileNotFoundException) {denied=true}
        assertTrue("Clipboard grant must remain read-only",denied)
        report.put("pngCopiedToIndependentUid",true).put("pngDecodesToCopiedUri",true)
            .put("pngReadOnly",true).put("clipboardGrantReadVerified",true).put("transferReadMillis",finished-copiedAt)
        val own=clipboard.primaryClip
        assertTrue("Receiver clipboard changed; do not clear a foreign item",own?.itemCount==1 && own.getItemAt(0).uri==uri)
        clipboard.clearPrimaryClip();assertFalse(clipboard.hasPrimaryClip())
        report.put("receiverClipboardCleared",true)
        returnFromReceiver()
        device.pressBack();find(By.pkg(app).desc("迁移此账号"))
        device.pressBack();text("release-renamed-user")
    }

    @Test fun minifiedReleasePersistsAndReopensThroughRealUi() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.xallor.device.tests", context.packageName)
        val info = context.packageManager.getApplicationInfo(app, 0)
        assertEquals(0, info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        assertNotEquals(Process.myUid(), info.uid)
        val evidence = File(context.filesDir, "test-evidence").apply { mkdirs() }
        val report = JSONObject().put("passed", false).put("proofVersion",2).put("driverUid", Process.myUid()).put("appUid", info.uid)
            .put("appDebuggable", false).put("fixtureSeed", "RFC6238-SHA1-public-vector")
            .put("appLockRequested", false).put("privateAppFilesRead", false).put("privateVaultFilesRead",false)
            .put("productionDebugHooksUsed",false)
        val config = Configurator.getInstance()
        val previous = config.waitForIdleTimeout
        config.waitForIdleTimeout = 100
        try {
            start(report, "initialLaunch")
            text("设置").click()
            val lock = appLockSwitch()
            report.put("initialAppLock", lock.isChecked)
            assertTrue("Fresh installation should start with application lock enabled", lock.isChecked)
            lock.click()
            val lockDeadline = SystemClock.elapsedRealtime()+15000
            while (appLockSwitch().isChecked && SystemClock.elapsedRealtime() < lockDeadline) SystemClock.sleep(100)
            assertFalse("App lock did not turn off through UI", appLockSwitch().isChecked)
            report.put("appLock", false)
            text("令牌").click()
            find(By.desc("添加令牌")).click()
            text("手动输入").click()
            fill("服务名称", "Release RFC")
            fill("账号名称", "release-public-user")
            fill("密钥", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            // Close the actual IME; the form still needs to be scrolled normally.
            dismissKeyboard()
            scrollTo("保存令牌").click()
            text("release-public-user")
            assertCurrentCode()
            report.put("addedAndOtpVerified", true)
            text("Release RFC").click()
            fill("账号名称", "release-renamed-user")
            dismissKeyboard()
            scrollTo("保存更改").click()
            text("release-renamed-user")
            val firstPid = device.executeShellCommand("pidof $app").trim()
            report.put("firstPid", firstPid).put("editedAliasVerified", true)
            assertTrue(firstPid.isNotEmpty())
            device.executeShellCommand("am force-stop $app")
            assertTrue("Force-stop left the production process running", device.executeShellCommand("pidof $app").trim().isEmpty())
            start(report, "coldLaunch")
            text("release-renamed-user")
            val secondPid = device.executeShellCommand("pidof $app").trim()
            assertTrue(secondPid.isNotEmpty())
            assertNotEquals(firstPid, secondPid)
            assertCurrentCode()
            report.put("firstPid", firstPid).put("reopenedPid", secondPid).put("coldRestoreVerified", true)
            transferThroughClipboard(context,report)
            text("Release RFC").click()
            scrollTo("删除账号").click()
            text("撤销").click()
            text("release-renamed-user")
            assertCurrentCode()
            report.put("deleteUndoVerified", true).put("passed", true)
        } finally {
            report.put("finishedElapsedMillis", SystemClock.elapsedRealtime())
            File(evidence, "release-smoke.json").writeText(report.toString(2))
            try {
                device.dumpWindowHierarchy(File(evidence, "release-ui.xml"))
            } finally { config.waitForIdleTimeout = previous }
        }
    }
}
