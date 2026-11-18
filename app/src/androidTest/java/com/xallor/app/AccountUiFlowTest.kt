package com.xallor.app

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountLocalCodec
import com.xallor.account.AccountLocalState
import com.xallor.app.security.DeviceVaultKey
import com.xallor.vault.EncryptedFileStore
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/** Actual Compose -> production controller/crypto/HTTP -> real CIO/SQLite/SMTP test service. */
@RunWith(AndroidJUnit4::class)
class AccountUiFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configureDedicatedDebugInstance() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug")
            check(!context.noBackupFilesDir.resolve("vault.bin").exists()) { "Requires explicit dedicated debug reset" }
            check(!context.noBackupFilesDir.resolve("vault-state").exists()) { "Requires explicit dedicated debug reset" }
            fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit())
        }
    }
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun visible(text: String) {
        try { rule.waitUntil(30_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        catch(failure: Throwable) {
            rule.activityRule.scenario.onActivity { activity ->
                val state=androidx.lifecycle.ViewModelProvider(activity)[VaultViewModel::class.java].accounts.state.value
                context.testEvidenceDirectory().resolve("account-ui-failure.json").writeText(buildJsonObject {
                    put("expected",text); put("route",state.route); put("busy",state.busy); put("ready",state.ready)
                    put("hasIdentity",state.info!=null); put("unlocked",state.unlocked); put("error",state.error)
                }.toString())
            }
            throw failure
        }
    }
    private fun tap(text: String) {
        val node=rule.onNode(hasText(text) and hasClickAction()).performScrollTo().assertIsEnabled()
        // IME inset/scroll animations can move a real touch target after Compose is otherwise idle.
        var previous: androidx.compose.ui.geometry.Rect?=null
        var stableSince=android.os.SystemClock.elapsedRealtime()
        rule.waitUntil(10_000) {
            val next=node.fetchSemanticsNode().boundsInWindow
            val now=android.os.SystemClock.elapsedRealtime()
            if(previous!=next) { previous=next;stableSince=now }
            now-stableSince>=350
        }
        node.assertIsDisplayed().performClick()
    }
    private fun field(label: String,value: String)=rule.onNodeWithContentDescription(label).performScrollTo().performTextReplacement(value)
    private fun settings()=rule.onNodeWithText("设置",useUnmergedTree=true).performClick()
    private fun loginEntry() { visible("登录/注册"); tap("登录/注册"); visible("密码登录") }
    private fun local(): AccountLocalState {
        var key: ByteArray?=null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host,false) { key=it.getOrThrow() } }
        val bytes=checkNotNull(key)
        try {
            EncryptedFileStore(context.noBackupFilesDir.resolve("account.bin").toPath(),bytes,"xallor:account-local:v1").use { store ->
                val raw=checkNotNull(store.read()); return try { AccountLocalCodec.decode(raw) } finally { raw.fill(0) }
            }
        } finally { bytes.fill(0) }
    }
    private fun code(email: String): String {
        val connection=URL("http://127.0.0.1:${fixture.getValue("controlPort").jsonPrimitive.int}/next-code").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=5_000; connection.readTimeout=15_000; connection.instanceFollowRedirects=false
            connection.setRequestProperty("Authorization","Bearer ${fixture.getValue("controlToken").jsonPrimitive.content}")
            assertEquals(200,connection.responseCode)
            val message=Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject
            assertEquals(email,message.getValue("email").jsonPrimitive.content)
            return message.getValue("code").jsonPrimitive.content
        } finally { connection.disconnect() }
    }
    private fun capture(name: String) {
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try {
            val target=context.testEvidenceDirectory().resolve(name)
            target.outputStream().use { assertTrue(rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)) }
        } finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }

    @Test fun passwordRegistrationEmailRecoveryAndEncryptedPersistence() {
        settings(); loginEntry(); capture("account-login.png")
        val email=fixture.getValue("email").jsonPrimitive.content
        field("邮箱",email); field("密码","public wrong password")
        tap("登录"); visible("邮箱、密码或验证码不正确，或登录已过期")
        field("密码",fixture.getValue("password").jsonPrimitive.content); tap("登录"); visible("退出登录")
        local().use { assertEquals(email,it.session!!.account.email); assertNotNull(it.root); assertNull(it.recovery) }
        tap("昵称"); field("昵称","UI Seed"); tap("保存"); visible("退出登录")
        rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
        rule.waitUntil(15_000) { local().use { !it.syncEnabled } }
        rule.activityRule.scenario.recreate(); settings(); visible("UI Seed"); tap("UI Seed"); visible("退出登录")
        local().use { assertEquals("UI Seed",it.session!!.account.nickname); assertFalse(it.syncEnabled); assertNotNull(it.root) }
        tap("退出登录"); visible("登录/注册")
        local().use { assertNull(it.session); assertNull(it.root) }

        loginEntry(); tap("创建账号")
        val registeredEmail="ui-register@example.test"
        field("昵称","UI Registered"); field("邮箱",registeredEmail)
        tap("获取验证码"); visible("重新获取")
        field("验证码",code(registeredEmail)); field("密码","public UI registration password")
        tap("创建账号"); visible("复制恢复密钥")
        tap("复制恢复密钥")
        var recovery=""
        rule.activityRule.scenario.onActivity {
            val clipboard=it.getSystemService(ClipboardManager::class.java)
            recovery=clipboard.primaryClip!!.getItemAt(0).text.toString()
            assertTrue(clipboard.primaryClipDescription!!.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
        }
        assertTrue(recovery.startsWith("xrk1_")); assertEquals(48,recovery.length)
        tap("完成"); visible("退出登录")
        val sealed=local().use { assertNotNull(it.recovery); it.root!!.sealSnapshot("UI account persisted root".toByteArray(),1,1) }
        val encrypted=context.noBackupFilesDir.resolve("account.bin").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(encrypted.contains(registeredEmail)); assertFalse(encrypted.contains(recovery)); assertFalse(encrypted.contains("public UI registration password"))
        tap("退出登录"); loginEntry(); tap("验证码登录")
        field("邮箱",registeredEmail); tap("获取验证码"); visible("重新获取")
        field("验证码",code(registeredEmail)); tap("登录"); visible("解锁云端数据")
        local().use { assertNotNull(it.session); assertNull(it.root); assertNull(it.recovery) }
        tap("使用恢复密钥")
        field("恢复密钥",fixture.getValue("recovery").jsonPrimitive.content)
        tap("解锁数据"); visible("操作未完成，请检查输入或重新验证；本地令牌保持不变")
        local().use { assertNull(it.root) }
        field("恢复密钥",recovery); tap("解锁数据"); visible("退出登录")
        local().use { assertArrayEquals("UI account persisted root".toByteArray(),it.root!!.openSnapshot(sealed,1,1)) }
        tap("修改密码"); field("新密码","public UI changed password"); tap("保存密码"); visible("退出登录")
        local().use { assertEquals(2L,it.session!!.account.keyRevision); assertNotNull(it.recovery) }
        rule.activityRule.scenario.recreate(); settings(); visible("UI Registered"); tap("UI Registered"); visible("退出登录")
        local().use { assertArrayEquals("UI account persisted root".toByteArray(),it.root!!.openSnapshot(sealed,1,1)) }
        capture("account-details.png")
        context.testEvidenceDirectory().resolve("account-resume-fixture.json").writeText(buildJsonObject {
            put("snapshot",com.xallor.protocol.WireBytes.encode(sealed)); put("pid",android.os.Process.myPid())
        }.toString())
        context.testEvidenceDirectory().resolve("account-ui.json").writeText(buildJsonObject {
            put("passed",true); put("passwordLogin",true); put("registration",true); put("smtpCodeLogin",true)
            put("recoveryUnlock",true); put("encryptedReopen",true); put("passwordChanged",true); put("syncPreferencePersisted",true)
        }.toString())
    }
}
