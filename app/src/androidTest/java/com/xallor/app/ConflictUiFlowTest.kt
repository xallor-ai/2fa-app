package com.xallor.app

import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.account.*
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Real Compose choices -> encrypted review -> production scheduler -> actual CIO/SQLite. */
@RunWith(AndroidJUnit4::class)
class ConflictUiFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configure() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            fixture=Json.parseToJsonElement(context.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit())
        }
    }
    private lateinit var model: VaultViewModel
    private fun waitFor(condition: ()->Boolean)=rule.waitUntil(45000,condition)
    private fun tap(text: String)=rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun field(name: String,value: String)=rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    private fun home() { rule.onNodeWithContentDescription("返回").performClick();rule.onNodeWithText("令牌",useUnmergedTree=true).performClick() }
    private fun account() { rule.onNodeWithText("设置",useUnmergedTree=true).performClick();tap(checkNotNull(model.accounts.state.value.info).nickname) }
    private fun toggle() {
        val before=model.accounts.state.value.syncEnabled
        rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.syncEnabled!=before }
    }
    private fun add(name: String,secret: String) {
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入")
        field("服务名称","GitHub");field("账号名称",name);field("密钥",secret);tap("保存令牌")
        waitFor { !model.state.value.busy && model.state.value.tokens.any { it.account==name } &&
            rule.onAllNodesWithText("设置",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun openReview() {
        waitFor { model.accounts.state.value.route=="account" && !model.accounts.state.value.busy && rule.onAllNodesWithText("处理同步冲突",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        tap("处理同步冲突");waitFor { !model.accounts.state.value.busy && model.accounts.state.value.review!=null }
    }
    private fun choice(text: String) {
        // Lazy list scroll targets the actual selectable row, never calls the controller directly.
        val before=checkNotNull(model.accounts.state.value.review)
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performClick()
        waitFor { model.accounts.state.value.let { state -> !state.busy &&
            (state.error!=null || state.review?.let { it.id==before.id && it.revision>before.revision }==true) } }
        assertNull(model.accounts.state.value.error)
    }
    private fun confirm() {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("确认并同步"))
        rule.onNodeWithText("确认并同步").performClick()
    }
    private fun keepBothVersions() {
        choice("保留两份")
        val chosen=model.accounts.state.value
        assertNull(chosen.error)
        assertEquals(MergeChoice.BOTH,chosen.review!!.fields.single().selected)
        // Both aliases still use one credential: the duplicate stage is a separate explicit choice.
        assertEquals(1,chosen.review.duplicates.size);assertFalse(chosen.review.ready)
        choice("全部保留");assertTrue(model.accounts.state.value.review!!.ready)
    }
    @Test fun persistedChoicesRequireApprovalCloudChangesInvalidateAndDuplicateChoiceConverges() {
        rule.activityRule.scenario.onActivity { model=ViewModelProvider(it)[VaultViewModel::class.java] }
        add("conflict-base","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        rule.onNodeWithText("设置",useUnmergedTree=true).performClick();tap("登录/注册")
        waitFor { model.accounts.state.value.ready }
        field("邮箱",fixture.getValue("email").jsonPrimitive.content);field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
        waitFor { model.accounts.state.value.syncStatus=="current" };toggle();assertFalse(model.accounts.state.value.syncEnabled)
        home();rule.onNodeWithText("GitHub").performClick();field("账号名称","local-choice");tap("保存更改")
        waitFor { !model.state.value.busy && rule.onAllNodesWithText("local-choice").fetchSemanticsNodes().isNotEmpty() &&
            rule.onAllNodesWithText("设置",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use { peer ->
            val email=fixture.getValue("email").jsonPrimitive.content;val parameters=peer.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                val session=derived.authenticationMaterial().use { it.useBytes { auth -> peer.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute() } }
                derived.unlock(peer.keys(session.accessToken,parameters.scope).execute().bundle).use { root ->
                    val initial=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    val proof=root.managementProof().use { it.useBytes(WireBytes::encode) }
                    peer.authorizeSync(session.accessToken,SyncAuthorize(initial.head.version.generation,initial.head.version.epoch,proof),parameters.scope).execute()
                    fun updateRemote(alias: String): SyncSnapshot {
                        val before=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                        SyncEncryption.open(before,root).use { source ->
                            val old=source.vault.entries.single()
                            old.secret.useBytes { TokenEntry(old.issuer,old.accountLabel,SecretBytes(it),old.parameters,old.id,alias) }.use { edited ->
                                SyncDocument(source.vault.copyOwned(entries=listOf(edited)),source.deletedGroups).use {
                                    peer.writeSnapshot(session.accessToken,SyncEncryption.prepare(it,root,before.head.version),parameters.scope).execute()
                                }
                            }
                        }
                        return peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    }
                    val remote=updateRemote("remote-choice")
                    account();toggle();waitFor { model.accounts.state.value.syncStatus=="conflict" };openReview()
                    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("确认并同步"));rule.onNodeWithText("确认并同步").assertIsNotEnabled()
                    keepBothVersions()
                    val savedId=model.accounts.state.value.review!!.id
                    rule.onNodeWithContentDescription("返回").performClick()
                    waitFor { model.accounts.state.value.syncStatus=="conflict" }
                    assertEquals(remote.head.version,peer.syncHead(session.accessToken,parameters.scope).execute().version)
                    openReview();assertEquals(MergeChoice.BOTH,model.accounts.state.value.review!!.fields.single().selected)
                    rule.activityRule.scenario.recreate()
                    waitFor { rule.onAllNodesWithText("local-choice").fetchSemanticsNodes().isNotEmpty() }
                    account();waitFor { model.accounts.state.value.syncStatus=="conflict" };openReview()
                    assertEquals(savedId,model.accounts.state.value.review!!.id)
                    assertEquals(MergeChoice.BOTH,model.accounts.state.value.review!!.fields.single().selected)
                    assertNotNull(model.accounts.state.value.review!!.duplicates.single().selected)
                    val newer=updateRemote("remote-newer")
                    confirm();waitFor { model.accounts.state.value.route=="account" && model.accounts.state.value.syncStatus=="conflict" }
                    assertEquals(newer.head.version,peer.syncHead(session.accessToken,parameters.scope).execute().version)
                    openReview();assertNotEquals(savedId,model.accounts.state.value.review!!.id)
                    assertNull(model.accounts.state.value.review!!.fields.single().selected)
                    val context=InstrumentationRegistry.getInstrumentation().targetContext
                    val output=context.getExternalFilesDir("test-evidence")!!.apply { mkdirs() }
                    rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) };rule.waitForIdle()
                    try { assertTrue(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(output.resolve("conflict-choices.png"))) }
                    finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
                    keepBothVersions();confirm();waitFor { model.accounts.state.value.syncStatus=="current" }
                    SyncEncryption.open(peer.syncSnapshot(session.accessToken,parameters.scope).execute(),root).use {
                        assertEquals(setOf("local-choice","remote-newer"),it.vault.entries.map { e -> e.displayAccount }.toSet())
                    }
                    // Independent imports of one credential must expose the separate duplicate-choice stage.
                    toggle();home();add("duplicate-local","JBSWY3DPEHPK3PXP")
                    val before=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    SyncEncryption.open(before,root).use { source ->
                        com.xallor.importer.OtpUri.parse("otpauth://totp/GitHub:duplicate-remote?secret=JBSWY3DPEHPK3PXP&issuer=GitHub").use { extra ->
                            SyncDocument(source.vault.copyOwned(entries=source.vault.entries+extra),source.deletedGroups).use {
                                peer.writeSnapshot(session.accessToken,SyncEncryption.prepare(it,root,before.head.version),parameters.scope).execute()
                            }
                        }
                    }
                    account();toggle();waitFor { model.accounts.state.value.syncStatus=="conflict" };openReview()
                    val duplicate=model.accounts.state.value.review!!.duplicates.single()
                    assertFalse(model.accounts.state.value.review!!.ready)
                    val index=duplicate.candidates.indexOfFirst { it.second.contains("duplicate-remote") };assertTrue(index>=0)
                    choice("保留第 ${index+1} 项");assertTrue(model.accounts.state.value.review!!.ready)
                    confirm();waitFor { model.accounts.state.value.syncStatus=="current" }
                    SyncEncryption.open(peer.syncSnapshot(session.accessToken,parameters.scope).execute(),root).use {
                        assertEquals(3,it.vault.entries.size);assertTrue(it.vault.entries.any { e -> e.accountLabel=="duplicate-remote" })
                        assertFalse(it.vault.entries.any { e -> e.accountLabel=="duplicate-local" })
                    }
                    waitFor { model.state.value.tokens.size==3 }
                    output.resolve("conflict-ui.json").writeText(buildJsonObject {
                        put("passed",true);put("persistedChoiceAfterRecreation",true);put("explicitApproval",true)
                        put("remoteChangeInvalidatesApproval",true);put("duplicateSelectionConverged",true);put("androidDevices",1)
                    }.toString())
                    peer.logout(session.accessToken).execute()
                }
            }
        } } finally { password.fill('\u0000') }
    }
}
