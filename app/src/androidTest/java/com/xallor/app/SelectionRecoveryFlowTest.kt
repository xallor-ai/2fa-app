package com.xallor.app

import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.xallor.backup.BackupService
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.nio.file.Files
import java.util.UUID
import java.util.regex.Pattern

/** Both repair entry points, old unlocked legacy still readable, real SAF/Keystore/backend. */
@RunWith(AndroidJUnit4::class)
class SelectionRecoveryFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object {
        @JvmStatic @BeforeClass fun configure() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            val fixture = JSONObject(context.filesDir.resolve("account-http-input.json").readText())
            check(context.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", false)
                .putString("debug_account_origin", "http://127.0.0.1:${fixture.getInt("port")}").commit())
        }
    }

    @Test fun damagedAndMissingSelectorsRestoreWithSystemProtectionWithoutLegacyFallback() {
        val h = CloudKeyRecoveryChecks(rule)
        val home = h.context.noBackupFilesDir
        val password = "public selector recovery backup"
        val retained = JSONArray()
        val prefix = "XALLOR-RETAINED-SELECTOR-1\n".toByteArray()
        val damaged = "corrupt-selector/../../outside".toByteArray() + byteArrayOf(-1)
        val backup = VaultDocument(listOf(TokenEntry("Backup Fixture", "selector-backup", SecretBytes(ByteArray(20) { 8 })))).use {
            BackupService.export(it, password.toCharArray())
        }
        val filename = "xallor-selector-${UUID.randomUUID()}.xallor"
        val uri = checkNotNull(h.context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        var phase = "setup"
        fun restart() {
            h.context.startActivity(Intent(h.context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            h.visible("保险库位置记录无效，原有文件已保留。恢复时需要系统验证"); h.tap("知道了")
            assertTrue(h.model().state.value.locked); assertTrue(h.model().state.value.appLock)
            assertTrue(h.model().state.value.recoveryAvailable); assertTrue(h.model().state.value.tokens.isEmpty())
        }
        fun retain(directory: java.io.File) {
            retained.put(JSONObject().put("directory", directory.relativeTo(home).path)
                .put("hashes", JSONObject(RecoveryAccountChecks.oldSnapshot(directory))))
        }
        try {
            h.context.contentResolver.openOutputStream(uri)!!.use { it.write(backup) }
            h.context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            h.peer { api, session, root ->
                val head = api.syncHead(session.accessToken, session.account.scope).execute()
                val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                api.authorizeSync(session.accessToken, SyncAuthorize(head.version.generation, head.version.epoch, proof), session.account.scope).execute()
                val group = TokenGroup(UUID(0, 2).toString(), "Cloud Group")
                SyncDocument(VaultDocument(listOf(TokenEntry("GitHub", "cloud-original", SecretBytes(ByteArray(20) { 9 }),
                    OtpParameters(OtpAlgorithm.SHA512, 8, 45), UUID(0, 1).toString(), "cloud-alias", group.id, "github")), listOf(group)),
                    setOf(UUID(0, 3).toString())).use { doc ->
                    api.writeSnapshot(session.accessToken, SyncEncryption.prepare(doc, root, head.version), session.account.scope).execute()
                }
            }
            rule.onNodeWithContentDescription("添加令牌").performClick(); h.tap("手动输入")
            h.fillToken("lost-local"); h.tap("保存令牌"); rule.awaitHomeToken("lost-local")
            assertFalse(h.model().state.value.appLock); assertFalse(h.model().keyProtection.requiresAuthentication)
            retain(home)
            phase = "malformed-selector"
            h.device.pressHome(); Files.write(home.resolve("active-vault").toPath(), damaged); restart()
            // A late settings callback must not rewrap the stale legacy key or weaken the recovery policy.
            val host = h.activity(); val brokenModel = h.model()
            InstrumentationRegistry.getInstrumentation().runOnMainSync { brokenModel.setLock(host, false) }
            assertTrue(brokenModel.state.value.appLock); h.checkRetained(retained)
            h.tap("从备份恢复"); h.tap("选择备份文件")
            val picker = Pattern.compile("com\\.(?:google\\.)?android\\.documentsui")
            assertTrue(h.device.wait(Until.hasObject(By.pkg(picker)), 15000))
            var file = h.device.wait(Until.findObject(By.text(filename)), 10000)
            if (file == null) {
                h.device.findObject(By.desc("Show roots"))?.click()
                h.device.wait(Until.findObject(By.text("Downloads")), 5000)?.click()
                file = h.device.wait(Until.findObject(By.text(filename)), 10000)
            }
            assertNotNull(file); file!!.click()
            h.field("备份密码", password); h.tap("查看备份"); h.visible("selector-backup")
            h.tap("恢复所选令牌"); h.cancelPin()
            h.visible("恢复未完成，原有数据已保留。请重试"); h.tap("知道了")
            assertArrayEquals(damaged, home.resolve("active-vault").readBytes())
            assertTrue(runCatching { VaultLocations(home.toPath()).current() }.isFailure); h.checkRetained(retained)
            phase = "backup-commit"
            h.tap("恢复所选令牌"); h.pin(); h.pin(); h.pin()
            rule.awaitHomeToken("selector-backup")
            val backupRoot = VaultLocations(home.toPath()).current().directory.toFile()
            assertNotEquals(home, backupRoot)
            assertArrayEquals(prefix + byteArrayOf(1) + damaged, backupRoot.resolve("retained-selection.bin").readBytes())
            assertTrue(h.model().state.value.appLock); assertNull(h.model().accounts.state.value.info)
            h.checkRetained(retained)

            phase = "missing-selector"
            val beforeLock = h.model(); h.device.pressHome(); h.waitFor { beforeLock.state.value.locked }
            retain(backupRoot); Files.delete(home.resolve("active-vault").toPath()); restart()
            h.tap("从云端恢复"); h.passwordPreview()
            rule.onNodeWithContentDescription("返回").performClick()
            assertFalse(home.resolve("active-vault").exists())
            assertTrue(runCatching { VaultLocations(home.toPath()).current() }.isFailure); h.checkRetained(retained)
            h.tap("从云端恢复"); h.passwordPreview()
            phase = "cloud-commit"
            h.tap("恢复令牌"); h.pin(); h.pin(); h.pin()
            rule.awaitHomeToken("cloud-alias"); h.current()
            val cloudRoot = VaultLocations(home.toPath()).current().directory.toFile()
            assertNotEquals(backupRoot, cloudRoot)
            assertArrayEquals(prefix + byteArrayOf(0), cloudRoot.resolve("retained-selection.bin").readBytes())
            h.persisted(false)
            h.add("after-cloud-restore"); h.current(); h.verifyRemote(setOf("cloud-original", "after-cloud-restore"))
            h.checkRetained(retained)
            h.context.testEvidenceDirectory().resolve("selection-recovery.json").writeText(JSONObject()
                .put("passed", true).put("systemPins", h.pins).put("damagedSelectorBackup", true).put("missingSelectorCloud", true)
                .put("systemPolicyForcedOn", true).put("cancelPreservedSelector", true).put("retainedSelectorVerified", true)
                .put("continuedSync", true).put("retained", retained).put("pid", android.os.Process.myPid())
                .put("selected", cloudRoot.relativeTo(home).path).toString())
        } catch (failure: Throwable) {
            h.context.testEvidenceDirectory().resolve("selection-recovery-failure.json").writeText(JSONObject()
                .put("phase", phase).put("type", failure.javaClass.name).put("systemPins", h.pins).toString())
            throw failure
        } finally { backup.fill(0); h.context.contentResolver.delete(uri, null, null) }
    }
}
