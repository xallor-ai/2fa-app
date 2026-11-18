package com.xallor.app

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.*
import com.xallor.account.AccountKeys
import com.xallor.account.AccountLocalCodec
import com.xallor.account.AccountVaultKey
import com.xallor.app.account.RecoveryStep
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import java.util.regex.Pattern

/** One real Android, actual Keystore invalidation/PIN, real backend; no injected local account state. */
@RunWith(AndroidJUnit4::class)
class CloudKeyRecoveryFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object {
        @JvmStatic @BeforeClass fun configure() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug")
            check(!context.noBackupFilesDir.resolve("vault-state").exists())
            val fixture = JSONObject(context.filesDir.resolve("account-http-input.json").readText())
            check(context.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", true)
                .putString("debug_account_origin", "http://127.0.0.1:${fixture.getInt("heldHeadPort")}").commit())
        }
    }
    @Test fun lostKeyRecoversByEmailAndPasswordThenContinuesSync() {
        val h = CloudKeyRecoveryChecks(rule)
        val retained = JSONArray()
        var phase = "seed"
        try {
            h.peer { api, session, root ->
                val before = api.syncHead(session.accessToken, session.account.scope).execute()
                val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                api.authorizeSync(session.accessToken, SyncAuthorize(before.version.generation, before.version.epoch, proof), session.account.scope).execute()
                val group = TokenGroup(UUID(0, 2).toString(), "Cloud Group")
                SyncDocument(VaultDocument(listOf(TokenEntry("GitHub", "cloud-original", SecretBytes(ByteArray(20) { 9 }),
                    OtpParameters(OtpAlgorithm.SHA512, 8, 45), UUID(0, 1).toString(), "cloud-alias", group.id, "github")), listOf(group)),
                    setOf(UUID(0, 3).toString())).use { document ->
                    api.writeSnapshot(session.accessToken, SyncEncryption.prepare(document, root, before.version), session.account.scope).execute()
                }
            }
            rule.onNodeWithContentDescription("添加令牌").performClick(); h.tap("手动输入"); h.pin()
            h.fillToken("lost-local"); h.tap("保存令牌"); rule.awaitHomeToken("lost-local")
            repeat(2) { index ->
                phase = "invalidate-$index"
                val old = VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory.toFile()
                val oldModel = h.model()
                h.device.pressHome(); h.waitFor { oldModel.state.value.locked && !oldModel.state.value.busy }
                val hashes = RecoveryAccountChecks.oldSnapshot(old)
                retained.put(JSONObject().put("directory", old.relativeTo(h.context.noBackupFilesDir).path)
                    .put("hashes", JSONObject(hashes)))
                val alias = JSONObject(old.resolve("key-envelope.json").readText()).getString("alias")
                check(alias.matches(Regex("xallor-vault-[0-9a-f-]{36}")))
                KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias); assertFalse(containsAlias(alias)) }
                h.returnToApp(); h.visible("设备密钥不可用，请从备份恢复"); h.tap("知道了"); h.tap("从云端恢复")
                if (index == 0) {
                    phase = "wrong-password-cancel-home-recreate"
                    h.field("邮箱", h.fixture.getString("email")); h.field("密码", "public wrong password")
                    h.tap("读取云端令牌"); h.waitFor { !h.model().cloudRecovery.state.value.busy && h.model().cloudRecovery.state.value.error != null }
                    assertTrue(h.model().cloudRecovery.state.value.rows.isEmpty())
                    phase = "cancel-held-real-response"
                    h.gate("POST")
                    h.field("密码", h.fixture.getString("password")); h.tap("读取云端令牌")
                    h.waitFor { h.gate("GET").getBoolean("prepared") }
                    assertEquals(200, h.gate("GET").getInt("upstreamStatus"))
                    val reading = h.model()
                    h.device.pressHome(); h.waitFor { !reading.cloudRecovery.state.value.busy }
                    h.gate("DELETE"); h.returnToApp(); h.visible("密码登录")
                    assertTrue(reading.cloudRecovery.state.value.rows.isEmpty())
                    assertEquals(hashes, RecoveryAccountChecks.oldSnapshot(old))
                    h.passwordPreview()
                    rule.onNodeWithContentDescription("返回").performClick()
                    assertEquals(old.toPath(), VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory)
                    assertEquals(hashes, RecoveryAccountChecks.oldSnapshot(old))
                    h.tap("从云端恢复"); h.passwordPreview()
                    h.device.pressHome(); h.returnToApp(); h.visible("密码登录")
                    assertTrue(h.model().cloudRecovery.state.value.rows.isEmpty())
                    h.passwordPreview(); rule.activityRule.scenario.recreate(); h.visible("密码登录")
                    assertTrue(h.model().cloudRecovery.state.value.rows.isEmpty())

                    phase = "email-identity-and-recovery-key"
                    h.tap("验证码登录"); h.field("邮箱", h.fixture.getString("email")); h.tap("发送验证码")
                    h.visible("重新发送验证码")
                    val code = h.code()
                    val wrong = (if (code.first() == '0') "1" else "0") + code.drop(1)
                    h.field("邮箱验证码", wrong); h.tap("验证邮箱")
                    h.waitFor { !h.model().cloudRecovery.state.value.busy && h.model().cloudRecovery.state.value.error != null }
                    assertEquals(RecoveryStep.EMAIL, h.model().cloudRecovery.state.value.step)
                    h.field("邮箱验证码", code); h.tap("验证邮箱"); h.visible("使用恢复密钥")
                    assertTrue(h.model().cloudRecovery.state.value.rows.isEmpty())
                    h.tap("使用恢复密钥"); h.field("恢复密钥", "wrong-key"); h.tap("读取云端令牌")
                    h.visible("无法解密云端数据，请检查输入后重试")
                    h.field("恢复密钥", h.fixture.getString("recovery")); h.tap("读取云端令牌"); h.visible("cloud-alias")
                    rule.onNodeWithContentDescription("恢复后账号同步").performScrollTo().performClick()
                    phase = "cancel-system-auth"
                    h.tap("恢复令牌"); h.cancelPin()
                    h.visible("恢复未完成，原有数据已保留。请重试")
                    assertEquals(old.toPath(), VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory)
                    assertEquals(hashes, RecoveryAccountChecks.oldSnapshot(old))
                } else {
                    phase = "password-recovery"
                    h.passwordPreview()
                }
                phase = "commit-$index"
                h.tap("恢复令牌"); h.pin(); h.pin(); h.pin()
                rule.awaitHomeToken("cloud-alias")
                assertEquals(hashes, RecoveryAccountChecks.oldSnapshot(old))
                val selected = VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory
                assertNotEquals(old.toPath(), selected)
                h.waitFor { h.model().accounts.state.value.ready && h.model().accounts.state.value.unlocked }
                assertEquals(h.fixture.getString("email"), h.model().accounts.state.value.info!!.email)
                assertEquals(index != 0, h.model().accounts.state.value.syncEnabled)
                h.persisted(index == 0)
                if (index == 0) {
                    h.tap("设置"); h.tap(h.model().accounts.state.value.info!!.nickname)
                    rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
                    h.current(); rule.onNodeWithContentDescription("返回").performClick(); h.tap("令牌")
                } else h.current()
                h.verifyRemote(setOf("cloud-original"))
                h.checkRetained(retained)
            }
            phase = "upload-after-cloud-recovery"
            h.add("after-cloud-restore"); h.current()
            h.verifyRemote(setOf("cloud-original", "after-cloud-restore")); h.checkRetained(retained)
            h.context.testEvidenceDirectory().resolve("cloud-key-recovery.json").writeText(JSONObject()
                .put("passed", true).put("systemPins", h.pins).put("emailRecovery", true).put("passwordRecovery", true)
                .put("homeAndRecreationClearedPreview", true).put("cancelPreservedOldVault", true)
                .put("heldRealResponseCancelled", true)
                .put("accountAndBaselineReopened", true).put("syncOffPreserved", true).put("continuedSync", true)
                .put("retained", retained).put("pid", android.os.Process.myPid())
                .put("selected", VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory.toFile().relativeTo(h.context.noBackupFilesDir).path).toString())
        } catch (failure: Throwable) {
            h.context.testEvidenceDirectory().resolve("cloud-key-recovery-failure.json").writeText(JSONObject()
                .put("phase", phase).put("type", failure.javaClass.name).put("systemPins", h.pins).toString())
            throw failure
        }
    }
}

@RunWith(AndroidJUnit4::class)
class CloudKeyRecoveryResumeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun newProcessReadsRestoredAccountAndContinuesSync() {
        val h = CloudKeyRecoveryChecks(rule)
        var phase = "restart"
        try {
        val input = InstrumentationRegistry.getArguments().getString("recoveryEvidence") ?: "cloud-key-recovery.json"
        check(input in setOf("cloud-key-recovery.json", "selection-recovery.json"))
        val before = JSONObject(h.context.testEvidenceDirectory().resolve(input).readText())
        assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        h.pin(); rule.awaitHomeToken("cloud-alias"); h.current()
        assertEquals(before.getString("selected"), VaultLocations(h.context.noBackupFilesDir.toPath()).current().directory.toFile().relativeTo(h.context.noBackupFilesDir).path)
        phase = "duplicate-seed-rejected"
        rule.onNodeWithContentDescription("添加令牌").performClick(); h.tap("手动输入")
        h.fillToken("after-cloud-restore"); h.field("账号名称", "duplicate-after-restart"); h.tap("保存令牌")
        h.visible("该令牌已存在"); h.tap("知道了")
        assertEquals(2, h.model().state.value.tokens.size)
        rule.onNodeWithContentDescription("返回").performClick(); rule.awaitHomeToken("cloud-alias")
        phase = "new-seed-upload"
        h.add("after-cloud-restart"); h.current()
        h.verifyRemote(setOf("cloud-original", "after-cloud-restore", "after-cloud-restart"))
        h.checkRetained(before.getJSONArray("retained"))
        h.context.testEvidenceDirectory().resolve("cloud-key-recovery-resume.json").writeText(JSONObject()
            .put("passed", true).put("differentProcess", true).put("systemPin", true).put("continuedSync", true)
            .put("duplicateSeedRejected", true)
            .put("oldFilesPreserved", true).put("pid", android.os.Process.myPid()).toString())
        } catch (failure: Throwable) {
            val state = runCatching { h.model().state.value }.getOrNull()
            h.context.testEvidenceDirectory().resolve("cloud-key-recovery-resume-failure.json").writeText(JSONObject()
                .put("phase", phase).put("type", failure.javaClass.name).put("error", state?.error)
                .put("locked", state?.locked).put("busy", state?.busy).put("tokenCount", state?.tokens?.size).toString())
            throw failure
        }
    }
}

internal class CloudKeyRecoveryChecks(private val rule: ComposeContentTestRule) {
    val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val fixture = JSONObject(context.filesDir.resolve("account-http-input.json").readText())
    private val pinSelector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    var pins = 0; private set
    fun waitFor(condition: () -> Boolean) = rule.waitUntil(60000, condition)
    fun visible(text: String) = waitFor { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    fun tap(text: String) {
        waitFor { rule.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
        val node = rule.onNode(hasText(text) and hasClickAction())
        val initiallyDisplayed=node.isDisplayed()
        var scrollCorrections=0
        if (!node.isDisplayed()) node.performScrollTo()
        var previous: androidx.compose.ui.geometry.Rect? = null
        var stableSince = android.os.SystemClock.elapsedRealtime()
        rule.waitUntil(10000) {
            val now = android.os.SystemClock.elapsedRealtime()
            if(!node.isDisplayed()) {
                // An unprotected initial form can resize for the IME after the
                // first scroll. Re-scroll only, never retry the business click.
                node.performScrollTo();scrollCorrections++;previous=null;stableSince=now;false
            } else {
                val next = node.fetchSemanticsNode().boundsInWindow
                if (previous != next) { previous = next; stableSince = now }
                now - stableSince >= 350
            }
        }
        node.assertIsDisplayed().assertIsEnabled()
        if(text=="保存令牌") context.testEvidenceDirectory().resolve("cloud-save-visible.json").writeText(JSONObject()
            .put("pid",android.os.Process.myPid()).put("initiallyDisplayed",initiallyDisplayed).put("displayed",node.isDisplayed())
            .put("bounds",node.fetchSemanticsNode().boundsInWindow.toString()).put("scrollCorrections",scrollCorrections).toString())
        node.performClick()
    }
    fun field(label: String, value: String) {
        waitFor { rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
        rule.onNodeWithContentDescription(label).performScrollTo().performTextReplacement(value)
    }
    fun activity(): MainActivity {
        var result: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
        }
        return checkNotNull(result)
    }
    fun model(): VaultViewModel {
        val host = activity(); var result: VaultViewModel? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = ViewModelProvider(host)[VaultViewModel::class.java] }
        return checkNotNull(result)
    }
    fun pin() {
        val field = device.wait(Until.findObject(pinSelector), 20000)
        assertNotNull("Missing system PIN", field); field!!.text = "123456"; device.pressEnter(); pins++
        val deadline = android.os.SystemClock.elapsedRealtime() + 20000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try { if (device.findObject(pinSelector)?.text.isNullOrEmpty()) return }
            catch (_: StaleObjectException) { return }
            Thread.sleep(100)
        }
        fail("System PIN did not complete")
    }
    fun cancelPin() {
        assertNotNull(device.wait(Until.findObject(pinSelector), 20000)); device.pressBack()
        if (!device.wait(Until.gone(pinSelector), 1500)) device.pressBack()
    }
    fun returnToApp() { context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    fun passwordPreview() {
        field("邮箱", fixture.getString("email")); field("密码", fixture.getString("password")); tap("读取云端令牌"); visible("cloud-alias")
    }
    fun emailRecoveryPreview() {
        tap("验证码登录"); field("邮箱", fixture.getString("email")); tap("发送验证码")
        visible("重新发送验证码")
        field("邮箱验证码", code()); tap("验证邮箱"); visible("使用恢复密钥")
        assertEquals(com.xallor.app.account.RecoveryStep.UNLOCK, model().cloudRecovery.state.value.step)
        assertTrue(model().cloudRecovery.state.value.rows.isEmpty())
        assertTrue(model().state.value.locked); assertTrue(model().state.value.tokens.isEmpty())
        assertNull(model().accounts.state.value.info); assertFalse(model().accounts.state.value.unlocked)
        rule.onAllNodesWithText("恢复令牌").assertCountEquals(0)
        val wrongRecovery="xrk1_"+WireBytes.encode(ByteArray(32) {7})
        assertNotEquals(fixture.getString("recovery"),wrongRecovery)
        tap("使用恢复密钥"); field("恢复密钥", wrongRecovery); tap("读取云端令牌")
        visible("无法解密云端数据，请检查输入后重试")
        assertEquals(com.xallor.app.account.RecoveryStep.UNLOCK, model().cloudRecovery.state.value.step)
        assertTrue(model().cloudRecovery.state.value.rows.isEmpty())
        field("恢复密钥", fixture.getString("recovery")); tap("读取云端令牌"); visible("cloud-alias")
        assertEquals(com.xallor.app.account.RecoveryStep.PREVIEW, model().cloudRecovery.state.value.step)
    }
    fun fillToken(name: String) {
        val publicSeed: Byte = when (name) { "lost-local" -> 31; "after-cloud-restore" -> 32; "after-cloud-restart" -> 33; else -> error("Unknown fixture") }
        field("服务名称", "Local Fixture"); field("账号名称", name)
        field("密钥", com.xallor.otp.Base32.encode(ByteArray(20) { publicSeed }))
    }
    fun add(name: String) {
        rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入"); fillToken(name); tap("保存令牌"); rule.awaitHomeToken(name)
    }
    fun current() = waitFor { val state = model().accounts.state.value; state.ready && state.unlocked && !state.busy && state.syncStatus == "current" }
    fun code(): String {
        val connection = URL("http://127.0.0.1:${fixture.getInt("controlPort")}/next-code").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000; connection.readTimeout = 15000
            connection.setRequestProperty("Authorization", "Bearer ${fixture.getString("controlToken")}")
            assertEquals(200, connection.responseCode)
            val message = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            assertEquals(fixture.getString("email"), message.getString("email")); return message.getString("code")
        } finally { connection.disconnect() }
    }
    fun gate(method: String): JSONObject {
        val connection = URL("http://127.0.0.1:${fixture.getInt("controlPort")}/head-gate").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000; connection.readTimeout = 15000; connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer ${fixture.getString("controlToken")}")
            assertEquals(200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    fun peer(action: (AccountClient, SessionReply, AccountVaultKey) -> Unit) {
        val password = fixture.getString("password").toCharArray()
        try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getInt("port")}")).use { api ->
            val email = fixture.getString("email"); val parameters = api.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope, parameters.password, password).use { derived ->
                val session = derived.authenticationMaterial().use { it.useBytes { bytes ->
                    api.passwordLogin(PasswordLogin(email, WireBytes.encode(bytes)), parameters.scope).execute()
                } }
                try { derived.unlock(api.keys(session.accessToken, parameters.scope).execute().bundle).use { action(api, session, it) } }
                finally { api.logout(session.accessToken).execute() }
            }
        } } finally { password.fill('\u0000') }
    }
    fun verifyRemote(expected: Set<String>) = peer { api, session, root ->
        SyncEncryption.open(api.syncSnapshot(session.accessToken, session.account.scope).execute(), root).use { doc ->
            assertEquals(expected, doc.vault.entries.map { it.accountLabel }.toSet())
            assertEquals(setOf(UUID(0, 3).toString()), doc.deletedGroups)
        }
    }
    fun persisted(recoveryKey: Boolean) {
        val selected = VaultLocations(context.noBackupFilesDir.toPath()).current().directory
        var opened: ByteArray? = null
        val host = activity(); val vm = model()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.keyProtection.open(host, true) { opened = it.getOrThrow() } }
        pin(); waitFor { opened != null }
        val key = checkNotNull(opened)
        try {
            EncryptedFileStore(selected.resolve("account.bin"), key, "xallor:account-local:v1").use { store -> store.inspect { raw ->
                AccountLocalCodec.decode(raw!!).use { account ->
                    assertEquals(fixture.getString("email"), account.session!!.account.email)
                    assertNotNull(account.root); assertEquals(recoveryKey, account.recovery != null)
                    assertEquals(!recoveryKey, account.syncEnabled)
                }
            } }
            LocalVaultRepository(selected, key).use { vault ->
                vault.initialize(); assertEquals(!recoveryKey, vault.journal.status().enabled)
                vault.readLocal().use { doc ->
                    assertEquals(OtpParameters(OtpAlgorithm.SHA512, 8, 45), doc.entries.single().parameters)
                    assertEquals("Cloud Group", doc.groups.single().name)
                }
            }
        } finally { key.fill(0) }
    }
    fun checkRetained(records: JSONArray) {
        for (i in 0 until records.length()) {
            val item = records.getJSONObject(i); val path = context.noBackupFilesDir.resolve(item.getString("directory"))
            val hashes = item.getJSONObject("hashes")
            assertEquals(hashes.keys().asSequence().associateWith { hashes.getString(it) }, RecoveryAccountChecks.oldSnapshot(path))
        }
    }
}
