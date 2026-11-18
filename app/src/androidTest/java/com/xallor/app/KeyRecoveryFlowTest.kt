package com.xallor.app

import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.app.security.DeviceVaultKey
import com.xallor.backup.BackupService
import com.xallor.model.*
import com.xallor.sync.*
import com.xallor.vault.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID
import java.util.regex.Pattern

/** Public independent backup, actual DocumentsUI + auth-per-use Keystore + new Activity. */
@RunWith(AndroidJUnit4::class)
class KeyRecoveryFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val pinSelector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    private val password = "independent-recovery-fixture-123"
    private var phase = "start"
    private var pins = 0

    companion object {
        @JvmStatic @BeforeClass fun configure() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            check(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            val damaged=RecoverySelectorFixture.state()!="legacy"
            if(damaged) {
                check(InstrumentationRegistry.getArguments().getString("recoveryCut") in setOf("before","after"))
                check(InstrumentationRegistry.getArguments().getString("recoveryAccount")!="true")
            }
            check(context.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", !damaged).commit())
            if (InstrumentationRegistry.getArguments().getString("recoveryAccount") == "true") {
                val fixture = JSONObject(context.filesDir.resolve("account-http-input.json").readText())
                check(context.getSharedPreferences("preferences", 0).edit()
                    .putString("debug_account_origin", "http://127.0.0.1:${fixture.getInt("port")}").commit())
            }
        }
    }
    private fun visible(text: String) = rule.waitUntil(20000) { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    private fun tap(text: String) {
        visible(text)
        val node = rule.onNode(hasText(text) and hasClickAction())
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun field(name: String, value: String) {
        rule.waitUntil(20000) { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
        rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    }
    private fun pin() {
        val field = device.wait(Until.findObject(pinSelector), 20000)
        assertNotNull("System PIN is absent at $phase", field)
        field!!.text = "123456"; device.pressEnter(); pins++
        // A following auth-per-use operation may already have opened a fresh empty PIN field.
        val deadline = android.os.SystemClock.elapsedRealtime() + 20000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try { if (device.findObject(pinSelector)?.text.isNullOrEmpty()) return }
            catch (_: androidx.test.uiautomator.StaleObjectException) { return }
            Thread.sleep(100)
        }
        fail("System PIN did not complete at $phase")
    }
    private fun returnToApp() {
        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun activeActivity(): MainActivity {
        var activity: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
        }
        return checkNotNull(activity)
    }
    private fun activeModel(): VaultViewModel {
        val activity = activeActivity()
        var model: VaultViewModel? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { model = ViewModelProvider(activity)[VaultViewModel::class.java] }
        return checkNotNull(model)
    }

    @Test fun unavailableKeyRestoresThroughSystemPickerAndNewProtectionWithoutOverwritingOldVault() {
        val group = TokenGroup(UUID.randomUUID().toString(), "Recovered Group")
        val source = VaultDocument(listOf(TokenEntry("GitHub", "restored-credential", SecretBytes(ByteArray(20) { 9 }),
            OtpParameters(OtpAlgorithm.SHA512, 8, 45), accountAlias = "recovered-alias", groupId = group.id, iconId = "github")), listOf(group))
        val backup = source.use { BackupService.export(it, password.toCharArray()) }
        val filename = "xallor-recovery-${UUID.randomUUID()}.xallor"
        val uri = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename); put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            InstrumentationRegistry.getArguments().getString("recoveryCut")?.let { cut ->
                check(cut in setOf("before","after"))
                val target=context.testEvidenceDirectory().resolve("recovery-$cut-fixture.json").toPath()
                val temporary=target.resolveSibling(target.fileName.toString()+".tmp")
                temporary.toFile().writeText(JSONObject().put("fixtureUri",uri.toString()).put("fixtureFilename",filename).toString())
                java.nio.file.Files.move(temporary,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            }
            context.contentResolver.openOutputStream(uri)!!.use { it.write(backup) }
            assertArrayEquals(backup, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            phase = "createOriginal"
            val selectorState=RecoverySelectorFixture.state()
            val damaged=selectorState!="legacy"
            rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入"); if(!damaged) pin()
            field("服务名称", "GitHub"); field("账号名称", "unavailable-original")
            field("密钥", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"); tap("保存令牌")
            rule.awaitHomeToken("unavailable-original")
            val account = if (InstrumentationRegistry.getArguments().getString("recoveryAccount") == "true")
                RecoveryAccountChecks(context, rule, ::activeModel) else null
            phase = "originalAccountLoginAndSync"
            account?.beforeLoss()
            val home = context.noBackupFilesDir
            val oldFiles = RecoveryAccountChecks.oldSnapshot(home)
            val oldVault = home.resolve("vault-state/state.bin").readBytes()
            val oldWrapper = home.resolve("key-envelope.json").readBytes()
            fun unchanged() {
                assertArrayEquals(oldVault, home.resolve("vault-state/state.bin").readBytes())
                assertArrayEquals(oldWrapper, home.resolve("key-envelope.json").readBytes())
                if(damaged) {
                    if(selectorState=="missing") assertFalse(home.resolve("active-vault").exists())
                    else assertArrayEquals(RecoverySelectorFixture.damagedBytes(),home.resolve("active-vault").readBytes())
                    assertTrue(runCatching {VaultLocations(home.toPath()).current()}.isFailure)
                } else assertEquals(home.toPath(), VaultLocations(home.toPath()).current().directory)
                assertEquals(oldFiles, RecoveryAccountChecks.oldSnapshot(home))
            }
            phase = "invalidateRealAlias"
            val alias = JSONObject(String(oldWrapper)).getString("alias")
            check(alias.matches(Regex("xallor-vault-[0-9a-f-]{36}")))
            device.pressHome()
            if(damaged) {
                KeyStore.getInstance("AndroidKeyStore").apply {load(null);assertTrue(containsAlias(alias))}
                assertFalse(JSONObject(String(oldWrapper)).getBoolean("locked"))
                if(selectorState=="missing") {
                    returnToApp()
                    rule.awaitHomeToken("unavailable-original")
                    val prior=PriorGenerationFixture.create(context,activeActivity())
                    context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    rule.awaitHomeToken("prior-selected")
                    assertEquals(prior.toPath(),VaultLocations(home.toPath()).current().directory)
                    assertFalse(activeModel().keyProtection.requiresAuthentication)
                    PriorGenerationFixture.record(context,prior)
                    device.pressHome()
                    java.nio.file.Files.delete(home.resolve("active-vault").toPath())
                } else java.nio.file.Files.write(home.resolve("active-vault").toPath(),RecoverySelectorFixture.damagedBytes())
                context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                visible("保险库位置记录无效，原有文件已保留。恢复时需要系统验证");tap("知道了")
                val host=activeActivity();val broken=activeModel()
                InstrumentationRegistry.getInstrumentation().runOnMainSync {broken.setLock(host,false)}
                assertTrue(broken.state.value.appLock);assertTrue(broken.state.value.tokens.isEmpty())
                assertFalse(broken.keyProtection.requiresAuthentication)
            } else {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias); assertFalse(containsAlias(alias)) }
                returnToApp(); visible("设备密钥不可用，请从备份恢复"); tap("知道了")
            }
            unchanged()
            tap("从备份恢复"); tap("选择备份文件")
            val picker = Pattern.compile("com\\.(?:google\\.)?android\\.documentsui")
            assertTrue(device.wait(Until.hasObject(By.pkg(picker)), 15000))
            var file = device.wait(Until.findObject(By.text(filename)), 10000)
            if (file == null) {
                device.findObject(By.desc("Show roots"))?.click()
                device.wait(Until.findObject(By.text("Downloads")), 5000)?.click()
                file = device.wait(Until.findObject(By.text(filename)), 10000)
            }
            assertNotNull("Public fixture missing in real DocumentsUI", file); file!!.click()
            phase = "wrongBackupPassword"
            visible("查看备份"); field("备份密码", "wrong"); tap("查看备份")
            visible("密码错误或备份文件无效，现有令牌未改变"); tap("知道了"); unchanged()
            field("备份密码", password); tap("查看备份"); visible("recovered-alias")
            InstrumentationRegistry.getArguments().getString("recoveryCut")?.let { cut ->
                check(cut in setOf("before","after"))
                phase="recoveryCut-$cut"
                RecoveryCutScenario.interrupt(context,cut,::tap,::pin,::activeModel,oldFiles,
                    uri.toString(),filename,source.entries.single().id,group.id) {pins}
                error("Recovery cut must be interrupted by the host")
            }
            phase = "recreatePreview"
            rule.activityRule.scenario.recreate(); visible("查看备份")
            rule.onNodeWithText("recovered-alias").assertDoesNotExist(); unchanged()
            field("备份密码", password); tap("查看备份"); visible("recovered-alias")
            phase = "leavePreview"
            device.pressHome(); returnToApp(); visible("查看备份")
            rule.onNodeWithText("recovered-alias").assertDoesNotExist(); unchanged()
            field("备份密码", password); tap("查看备份"); visible("recovered-alias")
            phase = "cancelNewProtection"
            tap("恢复所选令牌")
            assertNotNull(device.wait(Until.findObject(pinSelector), 20000)); device.pressBack()
            if (!device.wait(Until.gone(pinSelector), 1500)) device.pressBack()
            visible("恢复未完成，原有数据已保留。请重试"); tap("知道了"); unchanged()
            phase = "createAndVerifyNewProtection"
            tap("恢复所选令牌"); pin(); pin()
            phase = "newActivityUnlock"; pin()
            rule.awaitHomeToken("recovered-alias")
            rule.onNodeWithText("unavailable-original").assertDoesNotExist()
            assertArrayEquals(oldVault, home.resolve("vault-state/state.bin").readBytes())
            assertArrayEquals(oldWrapper, home.resolve("key-envelope.json").readBytes())
            val selected = VaultLocations(home.toPath()).current().directory
            assertNotEquals(home.toPath(), selected)
            var key: ByteArray? = null
            val activity = activeActivity()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val model = ViewModelProvider(activity)[VaultViewModel::class.java]
                assertTrue(model.state.value.appLock); assertFalse(model.accounts.state.value.unlocked)
                assertNull(model.accounts.state.value.info)
                model.keyProtection.open(activity, true) { key = it.getOrThrow() }
            }
            phase = "verifyPersistedVault"; pin()
            rule.waitUntil(15000) { key != null }
            val owned = checkNotNull(key)
            try { LocalVaultRepository(selected, owned).use { vault ->
                vault.initialize(); vault.readLocal().use { restored ->
                    val token = restored.entries.single()
                    assertEquals("restored-credential", token.accountLabel); assertEquals("recovered-alias", token.accountAlias)
                    assertEquals(OtpParameters(OtpAlgorithm.SHA512, 8, 45), token.parameters)
                    assertEquals("Recovered Group", restored.groups.single().name); assertEquals("github", token.iconId)
                }
            }
                phase = "newAccountLoginAndSync"
                account?.afterRecovery(owned, selected.toFile(), oldFiles)
            } finally { owned.fill(0) }
            context.testEvidenceDirectory().resolve("key-recovery.json").writeText(JSONObject()
                .put("passed", true).put("systemPins", pins).put("oldCiphertextPreserved", true)
                .put("wrongPasswordAndCancelPreservedSelection", true).put("homeClearedPreview", true).put("recreationClearedPreview", true)
                .put("newKeystoreWrapperVerified", true).put("newActivityReadSelectedVault", true)
                .put("pid", android.os.Process.myPid()).toString())
        } catch (failure: Throwable) {
            context.testEvidenceDirectory().resolve("key-recovery-failure.json").writeText(JSONObject()
                .put("phase", phase).put("type", failure.javaClass.name).put("systemPins", pins).toString())
            throw failure
        } finally { backup.fill(0); context.contentResolver.delete(uri, null, null) }
    }
}
