package com.xallor.app

import android.content.ClipboardManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xallor.importer.OtpUri
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real installed add/detail/transfer path. Public test credential, no bypassed encoder. */
@RunWith(AndroidJUnit4::class)
class TokenTransferCapacityTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()

    @Test fun oversizedQrKeepsCompleteUriCopyAndReturnsToDetail() {
        val issuer="测".repeat(256)
        val account="用".repeat(256)
        val expected=TokenEntry(issuer,account,SecretBytes(ByteArray(20) {42})).use(OtpUri::export)
        rule.onNodeWithText("设置",useUnmergedTree=true).performClick()
        rule.onNodeWithContentDescription("应用锁").performScrollTo().performClick()
        rule.onNodeWithText("令牌",useUnmergedTree=true).performClick()
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("粘贴 URI").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithContentDescription("otpauth URI").fetchSemanticsNodes().size==1 }
        rule.onNodeWithContentDescription("otpauth URI").performTextInput(expected)
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        rule.awaitHomeToken(account)
        rule.onNodeWithText(issuer).performClick()
        rule.onNodeWithContentDescription("迁移此账号").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithText("内容较长，无法生成二维码，请复制 URI").fetchSemanticsNodes().size==1 }
        rule.onNodeWithContentDescription("账号迁移二维码").assertDoesNotExist()
        rule.onNodeWithText("复制",useUnmergedTree=true).performClick()
        rule.onNodeWithText("已复制",useUnmergedTree=true).assertExists()
        rule.activityRule.scenario.onActivity { activity ->
            val clipboard=activity.getSystemService(ClipboardManager::class.java)
            assertEquals(expected,clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(clipboard.primaryClipDescription!!.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            clipboard.clearPrimaryClip()
        }
        androidx.test.uiautomator.UiDevice.getInstance(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()).pressBack()
        rule.onNodeWithText("账号详情").assertExists()
    }
}
