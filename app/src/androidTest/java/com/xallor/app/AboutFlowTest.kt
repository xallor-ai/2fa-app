package com.xallor.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.app.about.AboutConfiguration
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Actual APK/dialog/clipboard, plus a separately labelled Intent interception contract.
 * Requires the dedicated API 30 AOSP image without an email client. Never sends email. */
@RunWith(AndroidJUnit4::class)
class AboutFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }

    @Test fun applicationInformationContactAndPendingCommunities() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        context.assets.open("about/channels.json").bufferedReader().use {
            assertEquals(AboutConfiguration.pending(), AboutConfiguration.parse(it.readText()))
        }
        val device = UiDevice.getInstance(instrumentation)
        fun visible(text: String) = rule.waitUntil(10000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        fun keyboardVisible(expected: Boolean) = rule.waitUntil(10000) {
            var actual: Boolean? = null
            rule.activityRule.scenario.onActivity {
                actual = ViewCompat.getRootWindowInsets(it.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime())
            }
            actual == expected
        }
        fun capture(name: String) {
            // Let finite press/ripple animations settle before recording the visual state.
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
            captureVisibleScreenshot(device, context.testEvidenceDirectory().resolve(name))
        }
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("Xallor 2FA").performScrollTo().performClick()
        visible("版本")
        rule.onNodeWithText(BuildConfig.VERSION_NAME).assertExists().assertHasNoClickAction()
        rule.waitUntil(10000) { rule.onAllNodes(hasText("评价") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("评价").performClick()
        visible("应用尚未上架，暂无法评价")
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try {
            capture("about-page.png")
            rule.onNodeWithText("联系作者").performClick()
            rule.onNodeWithText("support@xallor.com").assertExists()
            rule.onNodeWithContentDescription("复制邮箱").performClick()
            rule.onNodeWithText("已复制邮箱").assertExists()
            rule.activityRule.scenario.onActivity { activity ->
                val clip = activity.getSystemService(ClipboardManager::class.java).primaryClip!!
                assertEquals("support@xallor.com", clip.getItemAt(0).text.toString())
                assertFalse(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            }
            capture("about-contact.png")

            // Observe the real button's outgoing Intent, without launching a mock email app
            // or claiming a delivered message. Remove the interceptor before the real failure path.
            var observed: Intent? = null
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action != Intent.ACTION_SENDTO) return null
                    observed = Intent(intent)
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
            instrumentation.addMonitor(monitor)
            try {
                rule.onNodeWithText("发送邮件").performClick()
                rule.runOnIdle {
                    assertEquals(Intent.ACTION_SENDTO, observed?.action)
                    assertEquals("mailto", observed?.data?.scheme)
                    assertEquals("support@xallor.com", observed?.data?.schemeSpecificPart)
                    assertNull(observed?.data?.fragment)
                    assertNull(observed?.extras)
                }
            } finally { instrumentation.removeMonitor(monitor) }
            rule.onNodeWithText("发送邮件").performClick()
            visible("未找到邮件应用，可复制邮箱后联系")
            rule.onNodeWithContentDescription("复制邮箱").assertIsEnabled()
            rule.onNodeWithContentDescription("关闭联系作者").performClick()
            rule.onNodeWithText("加入社区").performClick()
            rule.onNodeWithText("微信群").assertExists()
            rule.onNodeWithText("二维码待配置").assertExists()
            rule.onNodeWithText("抖音").assertExists()
            rule.onNodeWithText("链接待配置").assertExists()
            rule.onNode(hasText("微信群") and hasClickAction()).assertIsNotEnabled()
            rule.onNode(hasText("抖音") and hasClickAction()).assertIsNotEnabled()
            capture("about-community.png")
            device.pressBack()
            rule.onNodeWithContentDescription("关闭加入社区").assertDoesNotExist()
            rule.onNodeWithText("版本").assertExists()
            rule.onNodeWithText("隐私说明").performScrollTo().performClick()
            visible("本机保险库")
            capture("about-privacy.png")
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("当前版本说明"))
            rule.onNodeWithText("当前版本说明").assertExists()
            device.pressBack()
            visible("关于应用")
            rule.onNodeWithText("开源许可").performScrollTo().performClick()
            visible("搜索组件")
            rule.onNodeWithText("搜索组件").performClick()
            keyboardVisible(true)
            rule.onNodeWithText("搜索组件").performTextInput("KOTLIN-STDLIB")
            visible("kotlin-stdlib")
            capture("about-licenses.png")
            rule.onNodeWithText("kotlin-stdlib").performClick()
            visible("许可详情")
            rule.waitUntil(10000) { rule.onAllNodesWithText("TERMS AND CONDITIONS", substring = true).fetchSemanticsNodes().isNotEmpty() }
            keyboardVisible(false)
            capture("about-license-detail.png")
            device.pressBack()
            rule.waitForIdle()
            context.testEvidenceDirectory().resolve("license-back-semantics.txt")
                .writeText(rule.onRoot().printToString())
            capture("about-license-after-back.png")
            visible("kotlin-stdlib")
            rule.onNodeWithText("kotlin-stdlib").assertExists()
            device.pressBack()
            visible("版本")
            rule.onNodeWithText("版本").assertExists()
            rule.activityRule.scenario.recreate()
            visible("暂无令牌")
            rule.onNodeWithContentDescription("关闭联系作者").assertDoesNotExist()
        } catch (error: Throwable) {
            runCatching {
                context.testEvidenceDirectory().resolve("about-failure-semantics.txt").writeText(rule.onRoot().printToString())
                capture("about-failure.png")
            }
            throw error
        } finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
        context.testEvidenceDirectory().resolve("about-flow.json").writeText(JSONObject()
            .put("passed", true).put("realClipboardReadback", true).put("actualNoMailHandler", true)
            .put("mailIntentContractIntercepted", true).put("realMailComposerVerified", false)
            .put("emailSent", false).put("storeReviewVerified", false).put("communityJoinVerified", false)
            .put("communityPendingDisabled", true).put("privacyAndLicenseNavigation", true)
            .put("licenseSearchCaseInsensitive", true).put("activityRecreated", true).toString(2))
    }
}
