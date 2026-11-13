package com.xallor.device.tests

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Portable public file through actual SAF; never reads production-private storage. */
@RunWith(AndroidJUnit4::class)
class ReleaseBackupTest : ReleaseUiDriver() {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val picker=Pattern.compile("com\\.(?:google\\.)?android\\.documentsui")
    private val pinSelector=By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    private val password="public-release-backup-password-123"
    private val filename="xallor-r8-backup-${UUID.randomUUID()}.xallor"
    private var pins=0
    private var selectionConfirmations=0
    private fun pin() {
        find(pinSelector,20000).text="123456";device.pressEnter();pins++
        assertTrue(device.wait(Until.gone(pinSelector),20000))
    }
    private fun visibleField(label:String):UiObject2 {
        repeat(6) {
            device.findObject(By.pkg(app).desc(label))?.let { if(it.visibleBounds.height()>0) return it }
            device.swipe(device.displayWidth/2,device.displayHeight*4/5,device.displayWidth/2,device.displayHeight/3,15)
        }
        return find(By.pkg(app).desc(label))
    }
    private fun assertBackupCode() {
        while(System.currentTimeMillis()/1000%45 !in 3..41) SystemClock.sleep(100)
        val before=System.currentTimeMillis()/1000
        val actual=find(By.pkg(app).text(Pattern.compile("[0-9]{4} [0-9]{4}"))).text.replace(" ","")
        val after=System.currentTimeMillis()/1000
        fun expected(t:Long):String {
            val mac=Mac.getInstance("HmacSHA512");mac.init(SecretKeySpec("12345678901234567890".toByteArray(),"HmacSHA512"))
            val hash=mac.doFinal(ByteBuffer.allocate(8).putLong(t/45).array());val offset=hash.last().toInt() and 15
            val value=((hash[offset].toInt() and 127) shl 24) or ((hash[offset+1].toInt() and 255) shl 16) or
                ((hash[offset+2].toInt() and 255) shl 8) or (hash[offset+3].toInt() and 255)
            return (value%100000000).toString().padStart(8,'0')
        }
        assertTrue("Portable restore differs from independent SHA512/8/45 OTP",(before..after).any { expected(it)==actual })
    }
    private fun chooseDocument(confirmSelection:Boolean=false) {
        assertTrue(device.wait(Until.hasObject(By.pkg(picker)),20000))
        var file=device.wait(Until.findObject(By.pkg(picker).text(filename)),5000)
        if(file==null) {
            device.findObject(By.pkg(picker).desc("Show roots"))?.click()
            device.wait(Until.findObject(By.pkg(picker).text("Downloads")),5000)?.click()
            file=device.wait(Until.findObject(By.pkg(picker).text(filename)),10000)
        }
        assertNotNull("Public exported backup missing in actual DocumentsUI",file)
        // The independent reader deliberately exercises explicit selection; restores use a tap.
        if(confirmSelection) file!!.longClick() else file!!.click()
        // DocumentsUI may expose an explicit single-selection confirmation.
        // Confirm only our exact named document; never treat a highlighted row as a grant.
        val select=By.pkg(picker).res(Pattern.compile(".*:id/action_menu_select")).text("Select").enabled(true)
        val deadline=SystemClock.elapsedRealtime()+5000
        while(device.hasObject(By.pkg(picker)) && !device.hasObject(select) && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50)
        device.findObject(select)?.let {
            assertTrue(device.hasObject(By.pkg(picker).text("1 selected")))
            assertTrue(device.hasObject(By.pkg(picker).text(filename)))
            it.click();selectionConfirmations++
        }
    }
    private fun home() {text("令牌").click();find(By.pkg(app).desc("搜索账号"))}
    private fun openRestore() {text("设置").click();scrollTo("从备份恢复").click()}
    private fun selectRestore() {text("选择备份文件").click();chooseDocument();pin();text("查看备份")}
    private fun decrypt(value:String) {fill("备份密码",value);dismissKeyboard();text("查看备份").click()}
    private fun backHome() {find(By.pkg(app).desc("返回")).click();home()}

    @Test fun protectedReleaseExportsAndRestoresPortableFileWithIndependentGrantAndColdOtp() {
        assertEquals("com.xallor.device.tests",context.packageName)
        val info=context.packageManager.getApplicationInfo(app,0)
        assertNotEquals(Process.myUid(),info.uid);assertEquals(0,info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val out=File(context.filesDir,"test-evidence").apply {mkdirs()}
        val report=JSONObject().put("proofVersion",1).put("scenario","release-backup").put("passed",false)
            .put("driverUid",Process.myUid()).put("appUid",info.uid).put("appDebuggable",false)
            .put("privateAppFilesRead",false).put("productionDebugHooksUsed",false).put("filename",filename)
        val config=Configurator.getInstance();val originalIdle=config.waitForIdleTimeout;config.waitForIdleTimeout=100
        var phase="prepare";var saved=false;var primaryFailure:Throwable?=null
        var ownedDocument:android.net.Uri?=null
        try {
            start(report,"initialLaunch");text("设置").click();assertTrue(appLockSwitch().isChecked);appLockSwitch().click()
            val until=SystemClock.elapsedRealtime()+15000
            while(appLockSwitch().isChecked && SystemClock.elapsedRealtime()<until) SystemClock.sleep(100)
            assertFalse(appLockSwitch().isChecked);home()
            find(By.desc("添加令牌")).click();text("粘贴 URI").click()
            fill("otpauth URI","otpauth://totp/Release%20Backup:release-backup-user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Release%20Backup&algorithm=SHA512&digits=8&period=45")
            dismissKeyboard();scrollTo("保存令牌").click();text("release-backup-user");assertBackupCode()
            find(By.desc("管理分组")).click();find(By.desc("新增分组")).click()
            fill("分组名称","Backup");dismissKeyboard();text("保存分组").click();find(By.desc("编辑分组 Backup"))
            find(By.desc("返回")).click();home();text("Release Backup").click()
            text("未分组").click();text("Backup").click();fill("账号名称","release-backup-alias");dismissKeyboard()
            visibleField("图标").click();text("GitHub").click();scrollTo("保存更改").click();text("release-backup-alias");assertBackupCode()
            text("设置").click();appLockSwitch().click();pin();assertTrue(appLockSwitch().isChecked)
            phase="export";scrollTo("导出加密备份").click()
            fill("备份密码",password);fill("确认密码",password);dismissKeyboard();scrollTo("选择保存位置").click();pin()
            find(By.pkg(picker).clazz("android.widget.EditText"),20000).text=filename
            find(By.pkg(picker).text("SAVE")).click();saved=true;pin()
            text("备份已保存");text("完成").click();text("release-backup-alias");report.put("protectedExportSaved",true)
            phase="independent-document-grant"
            context.startActivity(Intent(context,BackupDocumentProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val exerciseSelection=android.os.Build.VERSION.SDK_INT>=36
            val confirmationsBeforeIndependentRead=selectionConfirmations
            chooseDocument(confirmSelection=exerciseSelection)
            val independentConfirmations=selectionConfirmations-confirmationsBeforeIndependentRead
            report.put("independentSelectionRequired",exerciseSelection)
                .put("independentSelectionConfirmations",independentConfirmations)
            assertEquals("Independent reader must exercise its declared selection mode",if(exerciseSelection) 1 else 0,independentConfirmations)
            val deadline=SystemClock.elapsedRealtime()+15000
            while(!BackupDocumentProbeActivity.answered && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50)
            val uri=checkNotNull(BackupDocumentProbeActivity.selected)
            context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)!!.use {
                assertTrue(it.moveToFirst());assertEquals(filename,it.getString(0))
            }
            // A mismatched or unverified grant must never authorize fixture deletion.
            ownedDocument=uri
            val bytes=context.contentResolver.openInputStream(uri)!!.use { input ->
                val output=ByteArrayOutputStream();val block=ByteArray(8192)
                while(true) {val n=input.read(block);if(n<0) break;check(output.size()+n<=1048576);output.write(block,0,n)}
                output.toByteArray()
            }
            assertTrue(bytes.size in 58..1048576);assertArrayEquals("XALE".toByteArray(),bytes.copyOfRange(0,4))
            File(out,"release-export.xallor").writeBytes(bytes);report.put("exportedBytes",bytes.size)
            bytes.fill(0);report.put("independentSafRead",true)
            start(report,"afterIndependentProbe");pin();text("release-backup-alias")
            phase="delete-and-cold-missing"
            text("Release Backup").click();scrollTo("删除账号").click();text("暂无令牌");text("撤销")
            assertTrue(device.wait(Until.gone(By.pkg(app).text("撤销")),15000))
            val originalPid=device.executeShellCommand("pidof $app").trim();device.executeShellCommand("am force-stop $app")
            assertTrue(device.executeShellCommand("pidof $app").trim().isEmpty());start(report,"deletedColdLaunch");pin()
            val deletedPid=device.executeShellCommand("pidof $app").trim();assertNotEquals(originalPid,deletedPid)
            text("暂无令牌");assertFalse(device.hasObject(By.pkg(app).text("release-backup-alias")))
            report.put("deletedColdVerified",true).put("undoExpiredNaturally",true)
            phase="wrong-password-and-preview-cancel"
            openRestore();selectRestore();decrypt("wrong-public-password")
            text("密码错误或备份文件无效，现有令牌未改变");text("知道了").click()
            assertFalse(device.hasObject(By.pkg(app).text("恢复所选令牌")))
            report.put("wrongPasswordRejected",true)
            decrypt(password);text("可恢复 1 · 已存在 0");text("release-backup-alias")
            backHome();text("暂无令牌");report.put("cancelPreviewKeptEmpty",true)
            phase="restore-and-duplicates"
            openRestore();selectRestore();decrypt(password);text("可恢复 1 · 已存在 0");text("恢复所选令牌").click()
            text("已恢复 1 个令牌");text("完成").click();text("release-backup-alias");text("Backup");assertBackupCode()
            report.put("restoreCommittedAndOtpVerified",true)
            openRestore();selectRestore();decrypt(password);text("可恢复 0 · 已存在 1")
            var restore=text("恢复所选令牌")
            while(restore.isEnabled && !restore.isClickable && restore.parent!=null) restore=requireNotNull(restore.parent)
            assertFalse("Duplicate restore must be disabled",restore.isEnabled)
            backHome();text("release-backup-alias")
            report.put("duplicateRestoreDisabled",true)
            phase="restored-cold"
            device.executeShellCommand("am force-stop $app");assertTrue(device.executeShellCommand("pidof $app").trim().isEmpty())
            start(report,"restoredColdLaunch");val finalPid=device.executeShellCommand("pidof $app").trim();assertNotEquals(deletedPid,finalPid)
            pin();text("release-backup-alias");text("Backup");assertBackupCode()
            text("Release Backup").click()
            val icon=visibleField("图标")
            // Compose may expose the value as an accessibility sibling of the
            // clickable semantics node. Bind it to the actual field rectangle.
            val iconValue=find(By.pkg(app).text("GitHub"))
            assertTrue(iconValue.visibleBounds.height()>0 && icon.visibleBounds.contains(iconValue.visibleBounds))
            text("Backup");scrollTo("TOTP · SHA512 · 8 位 / 45 秒")
            find(By.pkg(app).desc("迁移此账号")).click()
            val restoredUri=android.net.Uri.parse(find(By.pkg(app).textContains("otpauth://")).text)
            assertEquals("/Release Backup:release-backup-user",restoredUri.path)
            assertEquals("Release Backup",restoredUri.getQueryParameter("issuer"))
            assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",restoredUri.getQueryParameter("secret"))
            assertEquals("SHA512",restoredUri.getQueryParameter("algorithm"));assertEquals("8",restoredUri.getQueryParameter("digits"))
            assertEquals("45",restoredUri.getQueryParameter("period"));device.pressBack()
            report.put("restoredUriVerified",true)
            find(By.pkg(app).desc("返回")).click();text("设置").click();assertTrue(appLockSwitch().isChecked)
            report.put("firstPid",originalPid).put("deletedPid",deletedPid).put("restoredPid",finalPid)
                .put("coldRestoredOtpAndMetadata",true).put("restoredIconAndGroupVerified",true).put("appLock",true).put("passed",true)
        } catch(error:Throwable) {
            primaryFailure=error
            report.put("primaryFailureType",error.javaClass.name)
            throw error
        } finally {
            var removed=!saved
            ownedDocument?.let { uri ->
                removed=runCatching { DocumentsContract.deleteDocument(context.contentResolver,uri) }.getOrDefault(false)
            }
            val cleanupFailure=runCatching {
                report.put("fixtureDocumentRemoved",removed).put("systemPinInputs",pins).put("phase",phase)
                    .put("selectionConfirmations",selectionConfirmations)
                File(out,"release-backup.json").writeText(report.toString(2))
                device.dumpWindowHierarchy(File(out,"release-backup-ui.xml"))
                assertTrue("Public backup document was not removed",removed)
            }.exceptionOrNull()
            config.waitForIdleTimeout=originalIdle
            if(cleanupFailure!=null) {
                if(primaryFailure!=null) primaryFailure.addSuppressed(cleanupFailure) else throw cleanupFailure
            }
        }
    }
}
