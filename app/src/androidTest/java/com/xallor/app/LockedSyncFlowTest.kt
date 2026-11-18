package com.xallor.app

import android.app.KeyguardManager
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.account.AccountKeys
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.regex.Pattern

/** Real system PIN + Compose + encrypted local state + CIO/SQLite. Only response timing is controlled. */
@RunWith(AndroidJUnit4::class)
class LockedSyncFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private lateinit var model: VaultViewModel
    private var phase = "initial"
    private var pinCount = 0
    private val pinSelector get() = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configure() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName == "com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            check(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            fixture = Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",true)
                .putString("debug_account_origin", "http://127.0.0.1:${fixture.getValue("heldHeadPort").jsonPrimitive.int}").commit())
        }
    }
    private fun waitFor(timeout: Long = 60000, test: () -> Boolean) = rule.waitUntil(timeout, test)
    private fun field(name: String, value: String) {
        waitFor(15000) { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed().performTextReplacement(value)
    }
    private fun tap(text: String) {
        val node = rule.onNode(hasText(text) and hasClickAction())
        // Fixed navigation and dialog actions do not have a scrollable ancestor.
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun pin() {
        val input = device.wait(Until.findObject(pinSelector),15000)
        assertNotNull("System PIN input missing", input)
        input!!.text = "123456"; device.pressEnter()
        assertTrue(device.wait(Until.gone(pinSelector),15000))
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)),20000)); pinCount++
    }
    private fun add(name: String, secret: String, initial: Boolean = false) {
        rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入")
        if (initial) pin()
        field("服务名称", "GitHub"); field("账号名称",name); field("密钥",secret); tap("保存令牌")
        rule.awaitHomeToken(name)
    }
    private fun control(path: String, method: String = "GET"): JsonObject {
        val connection = URL("http://127.0.0.1:${fixture.getValue("controlPort").jsonPrimitive.int}/$path").openConnection() as HttpURLConnection
        connection.requestMethod = method; connection.connectTimeout = 5000; connection.readTimeout = 5000
        connection.setRequestProperty("Authorization", "Bearer ${fixture.getValue("controlToken").jsonPrimitive.content}")
        return try { assertEquals(200,connection.responseCode); Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject }
        finally { connection.disconnect() }
    }
    private fun lockedState() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertTrue(model.state.value.locked); assertTrue(model.state.value.tokens.isEmpty())
            assertTrue(model.state.value.groups.isEmpty()); assertFalse(model.accounts.state.value.ready)
            assertFalse(model.accounts.state.value.unlocked); assertNull(model.accounts.state.value.info)
            assertNull(model.accounts.recoveryText())
        }
    }
    @Test fun systemLockCancelsRealHeldResponseAndUnlockResumesMerge() {
        rule.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VaultViewModel::class.java] }
        try {
            phase = "createProtectedToken"; add("locked-original", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", initial = true)
            phase = "passwordLogin"; tap("设置"); tap("登录/注册")
            waitFor { model.accounts.state.value.ready }
            field("邮箱",fixture.getValue("email").jsonPrimitive.content)
            field("密码",fixture.getValue("password").jsonPrimitive.content); tap("登录")
            waitFor { model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus == "current" }
            assertTrue(model.state.value.appLock)
            val accountId = checkNotNull(model.accounts.state.value.info).scope.accountId
            val password = fixture.getValue("password").jsonPrimitive.content.toCharArray()
            try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use { peer ->
                val email = fixture.getValue("email").jsonPrimitive.content
                val parameters = peer.parameters(ParametersRequest(email)).execute()
                AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                    val session = derived.authenticationMaterial().use { it.useBytes { auth -> peer.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute() } }
                    derived.unlock(peer.keys(session.accessToken,parameters.scope).execute().bundle).use { root ->
                        var remote = peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                        SyncEncryption.open(remote,root).use { assertEquals("locked-original",it.vault.entries.single().accountLabel) }
                        rule.onNodeWithContentDescription("返回").performClick(); tap("令牌")
                        phase = "holdRealSyncHead"; control("head-gate", "POST")
                        add("locked-local-new", "JBSWY3DPEHPK3PXP")
                        waitFor(20000) { control("head-gate").getValue("prepared").jsonPrimitive.boolean }
                        assertEquals(200,control("head-gate").getValue("upstreamStatus").jsonPrimitive.int)
                        phase = "lockDuringResponse"
                        device.pressHome(); waitFor(15000) { model.state.value.locked && !model.accounts.state.value.ready }
                        lockedState()
                        val vault = context.noBackupFilesDir.resolve("vault-state/state.bin")
                        val account = context.noBackupFilesDir.resolve("account.bin")
                        val lockedVaultBytes = vault.readBytes(); val lockedAccountBytes = account.readBytes()
                        control("head-gate", "DELETE")
                        waitFor(10000) { control("head-gate").getValue("completed").jsonPrimitive.boolean }
                        assertFalse(control("head-gate").getValue("timedOut").jsonPrimitive.boolean)

                        phase = "remoteEditWhileLocked"
                        remote = peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                        SyncEncryption.open(remote,root).use { current ->
                            assertEquals(1,current.vault.entries.size) // The second local token has not uploaded.
                            val proof = root.managementProof().use { it.useBytes(WireBytes::encode) }
                            peer.authorizeSync(session.accessToken,SyncAuthorize(remote.head.version.generation,remote.head.version.epoch,proof),parameters.scope).execute()
                            val original = current.vault.entries.single()
                            original.secret.useBytes { bytes -> TokenEntry(original.issuer,original.accountLabel,SecretBytes(bytes),original.parameters,original.id,"peer-while-locked",original.groupId,original.iconId) }.use { edited ->
                                current.vault.copyOwned(entries=listOf(edited)).use { local -> SyncDocument(local.copyOwned(),current.deletedGroups).use { changed ->
                                    peer.writeSnapshot(session.accessToken,SyncEncryption.prepare(changed,root,remote.head.version),parameters.scope).execute()
                                } }
                            }
                        }
                        val requests = control("sync-count").getValue("requests").jsonPrimitive.long
                        val began = android.os.SystemClock.elapsedRealtime()
                        Thread.sleep(32000) // Real production 30-second poll interval; no test clock.
                        val heldMillis = android.os.SystemClock.elapsedRealtime() - began
                        assertEquals(requests,control("sync-count").getValue("requests").jsonPrimitive.long)
                        lockedState(); assertArrayEquals(lockedVaultBytes,vault.readBytes()); assertArrayEquals(lockedAccountBytes,account.readBytes())

                        phase = "cancelReentryAuthentication"
                        context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        assertNotNull(device.wait(Until.findObject(pinSelector),15000)); device.pressBack()
                        if (!device.wait(Until.gone(pinSelector),1500)) device.pressBack()
                        assertTrue(device.wait(Until.gone(pinSelector),10000))
                        waitFor(15000) { rule.onAllNodesWithText("知道了").fetchSemanticsNodes().isNotEmpty() }; tap("知道了")
                        rule.onNodeWithText("locked-original").assertDoesNotExist(); rule.onNodeWithText("locked-local-new").assertDoesNotExist()
                        lockedState(); assertArrayEquals(lockedVaultBytes,vault.readBytes()); assertArrayEquals(lockedAccountBytes,account.readBytes())
                        phase = "unlockAndAutomaticMerge"; tap("解锁"); pin()
                        waitFor { model.accounts.state.value.ready && model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus == "current" }
                        assertEquals(accountId,model.accounts.state.value.info?.scope?.accountId)
                        rule.awaitHomeToken("peer-while-locked"); rule.awaitHomeToken("locked-local-new")
                        assertEquals(2,model.state.value.tokens.size); assertTrue(model.state.value.appLock)
                        SyncEncryption.open(peer.syncSnapshot(session.accessToken,parameters.scope).execute(),root).use { synced ->
                            assertEquals(setOf("locked-original","locked-local-new"),synced.vault.entries.map { it.accountLabel }.toSet())
                            assertEquals("peer-while-locked",synced.vault.entries.single { it.accountLabel == "locked-original" }.displayAccount)
                        }
                        peer.logout(session.accessToken).execute()
                        phase = "complete"
                        context.testEvidenceDirectory().resolve("locked-sync.json").writeText(buildJsonObject {
                            put("passed",true); put("realSystemPinCount",pinCount); put("heldResponseFromRealBackend",true)
                            put("lockedMillis",heldMillis); put("zeroSyncRequestsWhileLocked",true)
                            put("lockedVaultAndAccountCiphertextUnchanged",true); put("cancelLeavesSessionClosed",true)
                            put("automaticMergeAfterUnlock",true); put("androidDevices",1)
                        }.toString())
                    }
                }
            } } finally { password.fill('\u0000') }
        } catch (failure: Throwable) {
            context.testEvidenceDirectory().resolve("locked-sync-failure.json").writeText(buildJsonObject {
                put("phase",phase); put("type",failure.javaClass.name); put("pinCount",pinCount)
                put("vaultLocked",model.state.value.locked); put("vaultBusy",model.state.value.busy)
                put("accountReady",model.accounts.state.value.ready); put("accountUnlocked",model.accounts.state.value.unlocked)
                put("syncStatus",model.accounts.state.value.syncStatus)
            }.toString())
            throw failure
        } finally { runCatching { control("head-gate","DELETE") } }
    }
}
