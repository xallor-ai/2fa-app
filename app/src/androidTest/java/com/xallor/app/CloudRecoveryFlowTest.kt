package com.xallor.app

import androidx.compose.ui.test.*
import android.view.WindowManager
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountLocalCodec
import com.xallor.app.security.DeviceVaultKey
import com.xallor.client.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/** Controlled lost-local-ACK boundary after a real HTTP commit; UI retries the actual stored request. */
@RunWith(AndroidJUnit4::class)
class CloudRecoveryFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configure() {
            val c=InstrumentationRegistry.getInstrumentation().targetContext
            check(c.packageName=="com.xallor.app.debug" && !c.noBackupFilesDir.resolve("vault-state").exists())
            fixture=Json.parseToJsonElement(c.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
            c.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit()
        }
    }
    private lateinit var model: VaultViewModel
    private fun waitFor(condition:()->Boolean)=rule.waitUntil(45000,condition)
    private fun tap(text:String) {
        val matcher=hasText(text) and hasClickAction()
        waitFor { rule.onAllNodes(matcher).fetchSemanticsNodes().size==1 }
        rule.onNode(matcher).let {
            if (text == "保存令牌" || text == "登录") it.performScrollTo() else it
        }.assertIsDisplayed().assertIsEnabled().performClick()
    }
    private fun field(name:String,value:String)=rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    private fun discoverPending(id:String) {
        rule.onNodeWithContentDescription("返回").performClick()
        waitFor { model.accounts.state.value.cloudPending?.id==id }
        tap("处理未确认的云端操作")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.route=="cloud" }
    }
    @Test fun persistedUnknownWritesAndClearsRetryExactlyAndAbandonDoesNotUndoServer() {
        rule.activityRule.scenario.onActivity { model=ViewModelProvider(it)[VaultViewModel::class.java] }
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入")
        field("服务名称","GitHub");field("账号名称","pending-local");field("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");tap("保存令牌")
        waitFor { rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().isNotEmpty() }
        tap("设置");tap("登录/注册");waitFor { model.accounts.state.value.ready }
        field("邮箱",fixture.getValue("email").jsonPrimitive.content);field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.syncStatus=="current" }
        tap("云端副本");waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloudLoaded }
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        val keyResult=AtomicReference<Result<ByteArray>?>(null)
        rule.activityRule.scenario.onActivity { activity -> DeviceVaultKey(c).open(activity,false) { keyResult.set(it) } }
        waitFor { keyResult.get()!=null }
        val key=keyResult.get()!!.getOrThrow()
        try { EncryptedFileStore(c.noBackupFilesDir.resolve("account.bin").toPath(),key,"xallor:account-local:v1").use { db ->
            val raw=db.read()!!
            val account=try { AccountLocalCodec.decode(raw) } finally { raw.fill(0) }
            account.use {
                val session=checkNotNull(account.session);val root=checkNotNull(account.root)
                AccountClient(AccountEndpoint.loopbackForTests(account.origin)).use { peer ->
                    val remote=AccountSyncRemote(peer,root.scope,{session.accessToken})
                    val source=remote.snapshot();val tokenId=model.state.value.tokens.single().id
                    val staged=CloudMutationStore(c.noBackupFilesDir.resolve("cloud-actions").toPath(),key,root.scope).use { actions ->
                        SyncEncryption.open(source,root).use { doc -> CloudEdits.edit(doc,tokenId,"GitHub","pending-remote",null,null).use { edited ->
                            actions.stageWrite(source,edited,root,VaultTime(System.currentTimeMillis(),1000,"test"))
                        } }
                    }
                    val receipt=remote.write(staged.write!!) // Deliberately omit local acknowledgment after an actual server commit.
                    discoverPending(staged.id)
                    assertEquals("pending-local",model.state.value.tokens.single().account)
                    rule.onNode(hasText("编辑") and hasClickAction()).assertIsNotEnabled()
                    rule.onNode(hasText("删除") and hasClickAction()).assertIsNotEnabled()
                    rule.onNode(hasText("清空云端副本") and hasClickAction()).assertIsNotEnabled()
                    val output=c.getExternalFilesDir("test-evidence")!!.apply { mkdirs() }
                    rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                    rule.waitForIdle()
                    try { assertTrue(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(output.resolve("cloud-pending.png"))) }
                    finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
                    rule.activityRule.scenario.recreate()
                    waitFor { model.accounts.state.value.ready && model.accounts.state.value.cloudPending?.id==staged.id }
                    tap("设置");tap(checkNotNull(model.accounts.state.value.info).nickname);tap("处理未确认的云端操作")
                    waitFor { !model.accounts.state.value.busy }
                    tap("重试原操作")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloudPending==null && model.accounts.state.value.cloud.singleOrNull()?.account=="pending-remote" }
                    assertEquals(receipt.head.version,remote.head().version)
                    assertEquals("pending-remote",model.accounts.state.value.cloud.single().account)
                    // Unsent pending request must also work after a fresh login, with automatic sync OFF.
                    val latest=remote.snapshot()
                    val unsent=CloudMutationStore(c.noBackupFilesDir.resolve("cloud-actions").toPath(),key,root.scope).use { actions ->
                        SyncEncryption.open(latest,root).use { doc -> CloudEdits.edit(doc,tokenId,"GitHub","session-retry",null,null).use { edited ->
                            actions.stageWrite(latest,edited,root,VaultTime(System.currentTimeMillis(),1000,"test"))
                        } }
                    }
                    discoverPending(unsent.id);tap("重新验证身份")
                    rule.onNodeWithContentDescription("账号同步").performClick()
                    waitFor { !model.accounts.state.value.busy && !model.accounts.state.value.syncEnabled }
                    field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.route=="account" && model.accounts.state.value.cloudPending?.id==unsent.id }
                    tap("处理未确认的云端操作");waitFor { !model.accounts.state.value.busy }
                    tap("重试原操作")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloudPending==null && model.accounts.state.value.cloud.singleOrNull()?.account=="session-retry" }
                    assertFalse(model.accounts.state.value.syncEnabled)
                    assertEquals("session-retry",model.accounts.state.value.cloud.single().account)
                    assertEquals(latest.head.version.revision+1,remote.head().version.revision)
                    assertEquals(remote.head(),remote.write(unsent.write!!).head)
                    assertEquals("pending-local",model.state.value.tokens.single().account)
                    val beforeClear=remote.head()
                    val clearing=CloudMutationStore(c.noBackupFilesDir.resolve("cloud-actions").toPath(),key,root.scope).use { it.stageClear(beforeClear,root) }
                    val cleared=remote.clear(clearing.clear!!)
                    discoverPending(clearing.id);tap("重试原操作")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloudPending==null && model.accounts.state.value.cloud.isEmpty() }
                    assertEquals(cleared.head,remote.head())
                    assertEquals(tokenId,model.state.value.tokens.single().id)
                    // A definitively obsolete request remains visible until the user abandons its local retry.
                    val obsolete=CloudMutationStore(c.noBackupFilesDir.resolve("cloud-actions").toPath(),key,root.scope).use { it.stageClear(beforeClear,root) }
                    discoverPending(obsolete.id);tap("重试原操作")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.error!=null }
                    assertEquals(obsolete.id,model.accounts.state.value.cloudPending!!.id)
                    rule.onNodeWithContentDescription("返回").performClick()
                    rule.onNode(hasText("退出登录") and hasClickAction()).performScrollTo().performClick()
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.info==null }
                    assertNull(model.accounts.state.value.cloudPending)
                    tap("登录/注册")
                    field("邮箱",fixture.getValue("email").jsonPrimitive.content)
                    field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.route=="account" && model.accounts.state.value.cloudPending?.id==obsolete.id }
                    tap("处理未确认的云端操作");waitFor { !model.accounts.state.value.busy }
                    tap("放弃待确认操作");tap("放弃重试")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloudPending==null }
                    assertEquals(cleared.head,remote.head())
                    assertEquals(tokenId,model.state.value.tokens.single().id)
                }
            }
        } } finally { key.fill(0) }
        c.getExternalFilesDir("test-evidence")!!.apply { mkdirs() }.resolve("cloud-recovery.json").writeText(buildJsonObject {
            put("passed",true);put("writeAckRetry",true);put("clearAckRetry",true);put("staleRequestExplicitAbandon",true)
            put("activityRecreation",true);put("controlledLostLocalAck",true);put("processDeath",false)
            put("freshSessionUnsentRetryWithSyncOff",true)
            put("logoutHidesPendingAndSameAccountRecovers",true)
        }.toString())
    }
}
