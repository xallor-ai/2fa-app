package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountKeys
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.VaultDocument
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/** Actual UI login/add/toggle -> automatic production scheduler -> real HTTP/SQLite, no manual sync trigger. */
@RunWith(AndroidJUnit4::class)
class AccountAutoSyncFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configure() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit())
        }
    }
    private lateinit var model: VaultViewModel
    private fun waitFor(timeout: Long=45000,condition: ()->Boolean) = rule.waitUntil(timeout,condition)
    private fun tap(text: String)=rule.onNode(hasText(text) and hasClickAction())
        .let {if(text=="保存令牌") it.performScrollTo() else it}.performClick()
    private fun field(name: String,value: String)=rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    private fun home() { rule.onNodeWithContentDescription("返回").performClick(); tap("令牌") }
    private fun account() {
        tap("设置")
        tap(checkNotNull(model.accounts.state.value.info).nickname)
    }
    private fun add(name: String,secret: String) {
        rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入")
        field("服务名称","GitHub"); field("账号名称",name); field("密钥",secret); tap("保存令牌")
        waitFor { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun syncCount(): Long {
        val connection=URL("http://127.0.0.1:${fixture.getValue("controlPort").jsonPrimitive.int}/sync-count").openConnection() as HttpURLConnection
        connection.connectTimeout=5000; connection.readTimeout=5000
        connection.setRequestProperty("Authorization","Bearer ${fixture.getValue("controlToken").jsonPrimitive.content}")
        return try { check(connection.responseCode==200); Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject.getValue("requests").jsonPrimitive.long }
        finally { connection.disconnect() }
    }
    @Test fun loginAutomaticallyUploadsOfflineEditsPauseMakesNoRequestsAndRemoteEditsRefreshHome() {
        rule.activityRule.scenario.onActivity { model=ViewModelProvider(it)[VaultViewModel::class.java] }
        add("auto-first","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        rule.onNodeWithText("设置",useUnmergedTree=true).performClick(); tap("登录/注册")
        waitFor { model.accounts.state.value.ready }
        field("邮箱",fixture.getValue("email").jsonPrimitive.content)
        field("密码",fixture.getValue("password").jsonPrimitive.content)
        PhysicalClickReadiness(rule, "physical-click-auto-sync-login.json").click(
            rule.onNode(hasText("登录") and hasClickAction()), scrollOnce = true,
            imePhase = PhysicalClickReadiness.ImePhase.EDITING)
        waitFor { model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus=="current" }
        rule.onNodeWithText("已同步").assertExists()
        val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use { peer ->
            val email=fixture.getValue("email").jsonPrimitive.content
            val parameters=peer.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                val session=derived.authenticationMaterial().use { it.useBytes { auth -> peer.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute() } }
                derived.unlock(peer.keys(session.accessToken,parameters.scope).execute().bundle).use { root ->
                    var snapshot=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    SyncEncryption.open(snapshot,root).use { assertEquals("auto-first",it.vault.entries.single().accountLabel) }
                    rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
                    waitFor { !model.accounts.state.value.busy && !model.accounts.state.value.syncEnabled }
                    Thread.sleep(1000) // Let an already received pre-cancellation request finish; no new request may follow.
                    val count=syncCount()
                    home(); add("auto-offline","JBSWY3DPEHPK3PXP")
                    Thread.sleep(32000) // Exceeds the production 30-second polling interval, no clock override.
                    assertEquals(count,syncCount())
                    snapshot=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    SyncEncryption.open(snapshot,root).use { assertEquals(1,it.vault.entries.size) }
                    account(); rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
                    waitFor { model.accounts.state.value.syncEnabled && model.accounts.state.value.syncStatus=="current" }
                    snapshot=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    SyncEncryption.open(snapshot,root).use { current ->
                        assertEquals(2,current.vault.entries.size)
                        val authorization=root.managementProof().use { it.useBytes(WireBytes::encode) }
                        peer.authorizeSync(session.accessToken,SyncAuthorize(snapshot.head.version.generation,snapshot.head.version.epoch,authorization),parameters.scope).execute()
                        val original=current.vault.entries.first { it.accountLabel=="auto-first" }
                        val edited=original.secret.useBytes { TokenEntry(original.issuer,original.accountLabel,SecretBytes(it),original.parameters,original.id,"peer-auto-alias",original.groupId,original.iconId) }
                        edited.use { entry -> current.vault.copyOwned(entries=current.vault.entries.map { if(it.id==entry.id) entry else it }).use { local ->
                            SyncDocument(local.copyOwned(),current.deletedGroups).use { changed ->
                                peer.writeSnapshot(session.accessToken,SyncEncryption.prepare(changed,root,snapshot.head.version),parameters.scope).execute()
                            }
                        } }
                    }
                    home()
                    waitFor { rule.onAllNodesWithText("peer-auto-alias").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(2,model.state.value.tokens.size)
                    account()
                    // Account details scroll independently of Home. On short
                    // displays logout is below the viewport; performClick alone
                    // does not scroll or prove that a real user can reach it.
                    rule.onNode(hasText("退出登录") and hasClickAction())
                        .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                    waitFor { model.accounts.state.value.ready && model.accounts.state.value.info==null }
                    assertEquals(2,model.state.value.tokens.size)
                    peer.logout(session.accessToken).execute()
                }
            }
        } } finally { password.fill('\u0000') }
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        context.filesDir.resolve("test-evidence").apply { mkdirs() }.resolve("auto-sync.json").writeText(buildJsonObject {
            put("passed",true); put("automaticUploadFromUi",true); put("offNoRequestsPastPollInterval",true)
            put("automaticRemoteRefresh",true); put("logoutPreservesLocal",true); put("androidDevices",1)
        }.toString())
    }
}
