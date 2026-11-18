package com.xallor.app

import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.model.OtpAlgorithm
import com.xallor.otp.Base32
import com.xallor.app.scanner.QrFrames
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import kotlin.math.abs

/** Actual MainActivity at host-selected Android width/font/night configuration.
 * Public fixtures use the production encrypted store; this is UI layout acceptance,
 * not a replacement for the separate manual-add or backend end-to-end tests. */
@RunWith(AndroidJUnit4::class)
class LayoutMatrixTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        @JvmStatic @BeforeClass fun fixture() {
            val instrumentation=InstrumentationRegistry.getInstrumentation()
            val context=instrumentation.targetContext
            check(InstrumentationRegistry.getArguments().getString("publicLayoutFixture")=="fresh-reset")
            check(BuildConfig.DEBUG && BuildConfig.ACCOUNT_ORIGIN.isEmpty())
            check(context.noBackupFilesDir.listFiles().orEmpty().isEmpty()) { "Requires host reset before every public layout case" }
            BackupFlowTest.resetDedicatedDebugFixture()
        }
        private const val LONG_ISSUER="GitHub Engineering Workspace"
        private const val LONG_ACCOUNT="layout.user.with.a.very.long.account.name@example.com"
        private const val SHORT_ACCOUNT="layout-six-digit"
    }
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val case get()=checkNotNull(args.getString("layoutCase"))
    private val issues=mutableListOf<String>()
    private val observations=JSONArray()
    private fun model()=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
    private fun waitFor(condition:()->Boolean)=rule.waitUntil(30000,condition)
    private fun checkLayout(value:Boolean,message:String) { if(!value) issues+=message }
    private fun rectJson(r:Rect)=JSONObject().put("left",r.left).put("top",r.top).put("right",r.right).put("bottom",r.bottom)
    private fun textLayout(node:SemanticsNodeInteraction):TextLayoutResult {
        var result:TextLayoutResult?=null
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val values=mutableListOf<TextLayoutResult>();check(action(values));result=values.single()
        }
        return checkNotNull(result)
    }
    private fun layoutJson(layout:TextLayoutResult)=JSONObject().put("sizeWidth",layout.size.width).put("sizeHeight",layout.size.height)
        .put("paragraphWidth",layout.multiParagraph.width.toDouble()).put("paragraphHeight",layout.multiParagraph.height.toDouble())
        .put("didOverflowWidth",layout.didOverflowWidth).put("didOverflowHeight",layout.didOverflowHeight)
        .put("exceededLines",layout.multiParagraph.didExceedMaxLines)
        .put("lines",JSONArray((0 until layout.lineCount).map {line->JSONObject()
            .put("left",layout.getLineLeft(line).toDouble()).put("right",layout.getLineRight(line).toDouble())
            .put("bottom",layout.getLineBottom(line).toDouble()).put("ellipsized",layout.isLineEllipsized(line))}))
    private fun glyphsFit(layout:TextLayoutResult):Boolean {
        // Compose 1.9.4's String semantics reconstruct MultiParagraph using parent max
        // constraints, while retaining the smaller measured Text size. Its paragraph
        // width is therefore not the ink width. Check actual lines and all characters.
        return !layout.multiParagraph.didExceedMaxLines &&
            (0 until layout.lineCount).all {line->!layout.isLineEllipsized(line) &&
                layout.getLineLeft(line)>=-1f && layout.getLineRight(line)<=layout.size.width+1f &&
                layout.getLineBottom(line)<=layout.size.height+1f} &&
            layout.getLineEnd(layout.lineCount-1,visibleEnd=false)==layout.layoutInput.text.length
    }
    private fun readable(text:String,allowEllipsis:Boolean=false):Rect =
        readableNode(rule.onNodeWithText(text,useUnmergedTree=true),text,allowEllipsis)
    private fun readableNode(node:SemanticsNodeInteraction,text:String,allowEllipsis:Boolean=false):Rect {
        val bounds=node.fetchSemanticsNode().boundsInWindow
        val layout=textLayout(node)
        observations.put(JSONObject().put("text",text).put("bounds",rectJson(bounds))
            .put("lineCount",layout.lineCount).put("visualOverflow",layout.hasVisualOverflow).put("layout",layoutJson(layout)))
        checkLayout(bounds.width>0 && bounds.height>0,"Invisible text: $text")
        if(!allowEllipsis) checkLayout(glyphsFit(layout) && bounds.height+1>=layout.size.height,"Clipped text: $text")
        return bounds
    }
    private fun control(label:String) {
        rule.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed()
        readableNode(rule.onNode(hasText(label) and hasAnyAncestor(hasClickAction()),useUnmergedTree=true),label)
    }
    private fun accountPages() {
        // These are the real logged-out screens. No send-code/login action is
        // invoked and the build has no service origin; this is layout, not auth.
        assertTrue(BuildConfig.ACCOUNT_ORIGIN.isEmpty())
        assertNull(model().accounts.state.value.info)
        rule.onNode(hasText("登录/注册") and hasClickAction()).performScrollTo().performClick()
        waitFor {rule.onAllNodesWithText("密码登录").fetchSemanticsNodes().isNotEmpty()}
        control("密码登录");control("验证码登录");control("登录")
        rule.onNodeWithContentDescription("密码").performScrollTo().assertIsDisplayed()
        capture("login-password")
        rule.onNode(hasText("验证码登录") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithContentDescription("验证码").performScrollTo().assertIsDisplayed()
        control("获取验证码");capture("login-code")
        rule.onNode(hasText("创建账号") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithContentDescription("昵称").performScrollTo().assertIsDisplayed()
        control("获取验证码");control("创建账号");capture("register")
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressBack()
        waitFor {rule.onAllNodesWithText("密码登录").fetchSemanticsNodes().isNotEmpty()}
        device.pressBack()
        waitFor {rule.onAllNodesWithText("分组管理").fetchSemanticsNodes().isNotEmpty()}
        assertNull(model().accounts.state.value.info)
    }
    private fun nav(label:String) {
        rule.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
        waitFor { if(label=="令牌") rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().size==1
            else rule.onAllNodes(hasText("分组管理") and hasClickAction()).fetchSemanticsNodes().size==1 }
    }
    private fun navState(label:String,selected:Boolean) {
        val node=rule.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()
        checkLayout(node.config.getOrNull(SemanticsProperties.Selected)==selected,"Navigation selected state: $label")
        checkLayout(node.config.getOrNull(SemanticsProperties.Role)==Role.Tab,"Navigation tab role: $label")
        checkLayout(node.boundsInWindow.height/context.resources.displayMetrics.density>=47.5f,"Navigation target below 48dp: $label")
    }
    private fun capture(page:String,expectedQr:String?=null) {
        rule.waitForIdle()
        var secured=false
        rule.activityRule.scenario.onActivity {secured=it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0;it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
        try {
            val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            val file=context.testEvidenceDirectory().resolve("ui-layout-$case-$page.png")
            if(expectedQr==null) captureVisibleScreenshot(device,file)
            else {
                var decoded=false
                // A legitimate QR can have a black center pixel. Decode the
                // actual compositor frame rather than treating that as black-out.
                for(attempt in 0 until 20) {
                    if(device.takeScreenshot(file)) {
                        val bitmap=BitmapFactory.decodeFile(file.path)
                        if(bitmap!=null) try {
                            val pixels=IntArray(bitmap.width*bitmap.height)
                            bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                            val y=ByteArray(pixels.size) {i->val c=pixels[i];(((c shr 16 and 255)*299+(c shr 8 and 255)*587+(c and 255)*114)/1000).toByte()}
                            decoded=QrFrames.decode(y,bitmap.width,bitmap.height)==expectedQr
                            y.fill(0);pixels.fill(0)
                        } finally {bitmap.recycle()}
                    }
                    if(decoded) break
                    Thread.sleep(150)
                }
                assertTrue("Rendered QR must be completely visible and decode to the original URI",decoded)
                observations.put(JSONObject().put("renderedQrDecoded",true))
            }
        }
        finally {rule.activityRule.scenario.onActivity {if(secured) it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
    }
    private fun transferPanel(uri:String) {
        var secured=false
        rule.activityRule.scenario.onActivity {
            secured=it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0
            it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        var opened=false
        try {
            // A public-fixture sheet inherits its flag when opened. Clearing
            // only the Activity after it exists cannot capture that window.
            rule.onNodeWithContentDescription("迁移此账号").performClick();opened=true
            waitFor {rule.onAllNodesWithContentDescription("账号迁移二维码").fetchSemanticsNodes().isNotEmpty()}
            rule.waitForIdle()
            val initial=rule.onNodeWithContentDescription("账号迁移二维码").fetchSemanticsNode().boundsInWindow
            observations.put(JSONObject().put("initialQrBounds",rectJson(initial)))
            val size=240f*context.resources.displayMetrics.density
            checkLayout(initial.width+1>=size && initial.height+1>=size,"Initial QR must be fully visible without another expansion gesture")
            capture("transfer-qr",uri)
            val uriText=rule.onNodeWithText(uri,useUnmergedTree=true)
            uriText.performScrollTo().assertIsDisplayed()
            checkLayout(glyphsFit(textLayout(uriText)),"URI text is internally clipped")
            rule.onNode(hasText("复制") and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
            rule.onNodeWithText("已复制",useUnmergedTree=true).performScrollTo().assertIsDisplayed()
            capture("transfer-uri")
        } finally {
            try {if(opened) UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()}
            finally {
                rule.activityRule.scenario.onActivity {
                    if(secured) it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    assertEquals(secured,it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0)
                }
            }
        }
        waitFor {rule.onAllNodesWithContentDescription("账号迁移二维码").fetchSemanticsNodes().isEmpty()}
        observations.put(JSONObject().put("publicSheetSecurityFlagRestored",true))
    }
    private fun add(issuer:String,account:String,digits:Int=6,period:String="30") {
        val count=model().state.value.tokens.size
        // Distinct public deterministic seeds: credential deduplication is deliberately active.
        val secret=Base32.encode(MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).copyOf(20))
        rule.runOnIdle {model().addManual(issuer,account,secret,OtpAlgorithm.SHA1,digits,period) {}}
        waitFor {!model().state.value.busy && model().state.value.tokens.size==count+1}
    }
    private fun inspectToken(issuer:String,account:String) {
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(account))
        val name=readable(issuer,true);val accountBounds=readable(account,true)
        val prefix="$issuer，$account，"
        val node=rule.onNode(SemanticsMatcher("Code for $account") {it.config.getOrNull(SemanticsProperties.ContentDescription)?.any {value->value.startsWith(prefix)}==true})
        val code=node.fetchSemanticsNode().boundsInWindow
        val text=textLayout(node)
        observations.put(JSONObject().put("codeFor",account).put("bounds",rectJson(code))
            .put("lineCount",text.lineCount).put("visualOverflow",text.hasVisualOverflow).put("layout",layoutJson(text)))
        checkLayout(text.lineCount==1 && glyphsFit(text),"OTP must fit on one line: $account")
        checkLayout(code.height+1>=text.size.height,"OTP is clipped by its viewport: $account")
        checkLayout(accountBounds.width/context.resources.displayMetrics.density>=60f,"Account has insufficient readable width: $account")
        checkLayout(!code.overlaps(accountBounds) && !code.overlaps(name),"OTP overlaps identity: $account")
        checkLayout(code.left>=0 && code.right<=context.resources.displayMetrics.widthPixels,"OTP outside window: $account")
        checkLayout(node.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)!=null,"OTP copy action missing")
    }
    @Test fun actualPagesRemainReadableAndReachable() {
        val config=context.resources.configuration
        val report=JSONObject().put("case",case).put("widthDp",config.screenWidthDp)
            .put("proofVersion",3).put("publicFixtureFreshReset",true).put("requestedDisplayHeightDp",args.getString("layoutHeight")!!.toInt())
            .put("resourceHeightDp",config.screenHeightDp).put("liveBackendLoginVerified",false)
            .put("fontScale",config.fontScale.toDouble()).put("night",config.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES)
            .put("fixture","Production ViewModel + encrypted store; public deterministic seeds; application lock OFF")
        try {
            assertEquals(args.getString("layoutWidth")!!.toInt(),config.screenWidthDp)
            assertEquals(args.getString("layoutScale")!!.toFloat(),config.fontScale,.01f)
            assertEquals(args.getString("layoutNight")=="true",config.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES)
            waitFor {!model().state.value.busy && !model().state.value.locked}
            rule.onNodeWithContentDescription("搜索账号").assertIsDisplayed()
            rule.onNodeWithText("全部").assertExists();rule.onNodeWithText("未分组").assertExists()
            rule.onNodeWithText("暂无令牌").assertIsDisplayed()
            capture("empty")
            val opened=AtomicBoolean(false)
            rule.runOnIdle {model().unlock(rule.activity) {opened.set(true)}}
            waitFor {opened.get() && !model().state.value.busy}
            add(LONG_ISSUER,LONG_ACCOUNT,8,"86400");add("GitHub",SHORT_ACCOUNT)
            inspectToken(LONG_ISSUER,LONG_ACCOUNT);inspectToken("GitHub",SHORT_ACCOUNT)
            navState("令牌",true);navState("设置",false)
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            capture("home")
            if(args.getString("layoutScope")!="home") {
                rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(LONG_ISSUER))
                rule.onNodeWithText(LONG_ISSUER).assertIsDisplayed().performClick()
                waitFor {rule.onAllNodesWithText("账号详情").fetchSemanticsNodes().size==1}
                capture("detail")
                val uri=checkNotNull(model().uri(model().state.value.tokens.first {it.account==LONG_ACCOUNT}.id))
                transferPanel(uri)
                rule.onNodeWithText("保存更改").performScrollTo().assertIsDisplayed()
                readable("保存更改");readable("删除账号")
                val save=rule.onNode(hasText("保存更改") and hasClickAction()).fetchSemanticsNode().boundsInWindow
                val remove=rule.onNode(hasText("删除账号") and hasClickAction()).fetchSemanticsNode().boundsInWindow
                checkLayout(abs(save.width-remove.width)<=1 && abs(save.height-remove.height)<=1,"Detail buttons must have equal size")
                capture("detail-actions")
                rule.onNodeWithContentDescription("返回").performClick()
                waitFor {rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().size==1}
                repeat(8) {add("List service $it","scroll-fixture-$it")}
                val searchBefore=rule.onNodeWithContentDescription("搜索账号").fetchSemanticsNode().boundsInWindow
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
                val searchAfter=rule.onNodeWithContentDescription("搜索账号").fetchSemanticsNode().boundsInWindow
                checkLayout(searchBefore==searchAfter,"Search moved while list scrolled")
                nav("设置");navState("令牌",false);navState("设置",true)
                rule.onNodeWithText("从 Google Authenticator 迁入").performScrollTo().assertIsDisplayed()
                readable("从 Google Authenticator 迁入")
                capture("settings")
                rule.onNode(hasText("Xallor 2FA") and hasClickAction()).performScrollTo().assertIsDisplayed()
                // performScrollTo only moves to the scroll viewport edge, not past the
                // floating navigation. A real swipe reaches the reserved trailing space.
                rule.onNode(hasScrollAction()).performTouchInput {swipeUp()}
                rule.waitForIdle()
                val last=rule.onNode(hasText("Xallor 2FA") and hasClickAction()).fetchSemanticsNode().boundsInWindow
                val bottomNav=rule.onNode(hasText("设置") and hasClickAction()).fetchSemanticsNode().boundsInWindow
                observations.put(JSONObject().put("settingsLast",rectJson(last)).put("navigation",rectJson(bottomNav)))
                checkLayout(last.bottom<=bottomNav.top,"Final settings row is covered by capsule navigation")
                accountPages()
                nav("令牌")
                rule.runOnIdle {model().saveGroup(null,"团队协作与工作专用分组") {}}
                waitFor {!model().state.value.busy && model().state.value.groups.size==1}
                rule.onNodeWithContentDescription("管理分组").performClick()
                waitFor {rule.onAllNodesWithContentDescription("新增分组").fetchSemanticsNodes().size==1}
                readable("团队协作与工作专用分组");readable("新建分组")
                capture("groups")
                rule.onNodeWithContentDescription("新增分组").performClick()
                readable("保存分组");capture("group-editor")
            }
            report.put("passed",issues.isEmpty())
            assertTrue(issues.joinToString("\n"),issues.isEmpty())
        } catch(error:Throwable) {
            report.put("passed",false).put("failure",error.toString())
            runCatching {capture("failure");context.testEvidenceDirectory().resolve("ui-layout-$case-semantics.txt")
                .writeText(rule.onAllNodes(isRoot(),useUnmergedTree=true).printToString())}.exceptionOrNull()?.let {error.addSuppressed(it)}
            throw error
        } finally {
            report.put("observations",observations).put("issues",JSONArray(issues))
            context.testEvidenceDirectory().resolve("ui-layout-$case.json").writeText(report.toString(2))
        }
    }
}
