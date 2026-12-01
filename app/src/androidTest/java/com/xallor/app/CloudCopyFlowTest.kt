package com.xallor.app

import android.view.WindowManager
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.protocol.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Real cloud-copy list/edit/delete/clear controls; local vault remains a separate source. */
@RunWith(AndroidJUnit4::class)
class CloudCopyFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val clicks by lazy { PhysicalClickReadiness(rule, "physical-click-account-ui.json") }
    companion object { lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun setup() { val c=InstrumentationRegistry.getInstrumentation().targetContext
            check(c.packageName=="com.xallor.app.debug" && !c.noBackupFilesDir.resolve("vault-state").exists())
            fixture=Json.parseToJsonElement(c.filesDir.resolve("account-http-input.json").readText()).jsonObject
            c.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false).putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit()
        }
    }
    private lateinit var model: VaultViewModel
    private fun waitFor(condition:()->Boolean) {
        try { rule.waitUntil(45000,condition) }
        catch (failure: Throwable) {
            runCatching {
                val state=model.accounts.state.value
                val report=buildJsonObject {
                    put("route",state.route);put("ready",state.ready);put("busy",state.busy)
                    put("hasIdentity",state.info!=null);put("unlocked",state.unlocked)
                    put("syncEnabled",state.syncEnabled);put("syncStatus",state.syncStatus)
                    put("errorPresent",state.error!=null)
                }
                InstrumentationRegistry.getInstrumentation().targetContext.testEvidenceDirectory()
                    .resolve("cloud-copy-failure.json").writeText(report.toString())
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }
    private fun tap(text:String) {
        val matcher=hasText(text) and hasClickAction()
        waitFor { rule.onAllNodes(matcher).fetchSemanticsNodes().size==1 }
        rule.onNode(matcher).let {
            if (text == "保存令牌" || text == "登录") it.performScrollTo() else it
        }.assertIsDisplayed().assertIsEnabled().performClick()
    }
    private fun field(name:String,value:String)=rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    private fun add(name:String,secret:String) { rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入");field("服务名称","GitHub");field("账号名称",name);field("密钥",secret);tap("保存令牌");waitFor { model.state.value.tokens.any { it.account==name } && rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().isNotEmpty() } }
    @Test fun listEditDeleteAndClearCloudKeepLocalData() {
        rule.activityRule.scenario.onActivity { model=ViewModelProvider(it)[VaultViewModel::class.java] }
        add("cloud-local","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        add("cloud-second","JBSWY3DPEHPK3PXP")
        tap("设置");tap("登录/注册");waitFor { model.accounts.state.value.ready }
        field("邮箱",fixture.getValue("email").jsonPrimitive.content);field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
        waitFor { model.accounts.state.value.syncStatus=="current" }
        waitFor { model.accounts.state.value.route=="account" && !model.accounts.state.value.busy && rule.onAllNodesWithText("云端副本",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("账号同步").performClick()
        waitFor { !model.accounts.state.value.busy && !model.accounts.state.value.syncEnabled }
        val original=model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) }
        tap("云端副本");waitFor { model.accounts.state.value.cloudLoaded && !model.accounts.state.value.busy }
        assertEquals(2,model.accounts.state.value.cloud.size)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val output=context.testEvidenceDirectory()
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try { captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),output.resolve("cloud-copies.png")) }
        finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
        rule.onAllNodes(hasText("编辑") and hasClickAction())[0].performClick()
        field("服务名称","GitHub Cloud");field("显示名称","cloud-edited")
        rule.onNodeWithContentDescription("图标").performScrollTo().performClick()
        rule.onNode(hasText("Google") and hasClickAction()).performScrollTo().performClick()
        val editing = rule.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        clicks.click(rule.onNode(hasText("保存更改") and hasClickAction()), scrollOnce = true,
            imePhase = if (editing) PhysicalClickReadiness.ImePhase.EDITING else PhysicalClickReadiness.ImePhase.HIDDEN)
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloud.any { it.issuer=="GitHub Cloud" } }
        assertEquals("google",model.accounts.state.value.cloud.single {it.issuer=="GitHub Cloud"}.icon)
        rule.onNodeWithContentDescription("返回").performClick();tap("云端副本")
        waitFor { model.accounts.state.value.cloudLoaded && !model.accounts.state.value.busy }
        assertEquals("google",model.accounts.state.value.cloud.single {it.issuer=="GitHub Cloud"}.icon)
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        rule.onAllNodes(hasText("删除") and hasClickAction())[0].performClick()
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloud.size==1 }
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        tap("清空云端副本");waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloud.isEmpty() }
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("账号同步").performClick()
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.syncStatus=="reset" }
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        rule.activityRule.scenario.recreate()
        waitFor { model.accounts.state.value.ready && model.accounts.state.value.syncStatus=="reset" }
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        tap("设置");tap(checkNotNull(model.accounts.state.value.info).nickname)
        tap("恢复同步")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.resetPreview!=null }
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try { captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),output.resolve("sync-reset.png")) }
        finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
        tap("确认恢复同步")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.error!=null }
        assertEquals("syncReset",model.accounts.state.value.route)
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        tap("重新验证身份")
        field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.route=="account" }
        tap("恢复同步")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.resetPreview!=null }
        // Reauthentication alone must not restart synchronization.
        assertEquals("syncReset",model.accounts.state.value.route)
        tap("确认恢复同步")
        waitFor { !model.accounts.state.value.busy && model.accounts.state.value.syncStatus=="current" }
        tap("云端副本");waitFor { !model.accounts.state.value.busy && model.accounts.state.value.cloud.size==2 }
        assertEquals(original,model.state.value.tokens.associate { it.id to Triple(it.issuer,it.account,it.iconId) })
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        c.testEvidenceDirectory().resolve("cloud-copies.json").writeText(buildJsonObject { put("passed",true);put("listed",true);put("edited",true);put("iconRemoteReload",true);put("localIconsPreserved",true);put("deleted",true);put("cleared",true);put("syncOffLocalMetadataUnchanged",true);put("resetOnEnable",true);put("activityRecreation",true);put("reauthAndExplicitRecreate",true);put("androidDevices",1) }.toString())
    }
}
