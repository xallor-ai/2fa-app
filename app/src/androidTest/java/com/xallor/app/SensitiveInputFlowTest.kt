package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensitiveInputFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }

    @Test fun realScreensProtectSeedUriPasswordsAndCodeWithoutBreakingSearchOrTyping() {
        val probe = SensitiveImeProbe(rule)
        var passed = false
        fun field(name: String, value: String) {
            rule.waitUntil(15000) { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty() }
            val node = rule.onNodeWithContentDescription(name)
            if (name != "搜索账号") node.performScrollTo()
            node.performTextReplacement(value)
        }
        try {
            field("搜索账号", "public-search"); probe.sample("搜索账号", false)
            field("搜索账号", "")
            rule.onNodeWithContentDescription("添加令牌").performClick()
            rule.onNodeWithText("手动输入").performClick()
            field("密钥", "JBSWY3DPEHPK3PXP"); probe.sample("密钥", true)
            field("服务名称", "PublicControl"); probe.sample("服务名称", false)
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithContentDescription("添加令牌").performClick()
            rule.onNodeWithText("粘贴 URI").performClick()
            field("otpauth URI", "otpauth://totp/Public:test?secret=JBSWY3DPEHPK3PXP&issuer=Public")
            probe.sample("otpauth URI", true)
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
            rule.onNodeWithText("登录/注册").performClick()
            val password = "public-password"
            field("密码", password); probe.sample("密码", true, tag = "login-hidden")
            probe.typeAndDelete("密码", password)
            rule.onNodeWithContentDescription("显示密码").performClick()
            probe.sample("密码", true, tag = "login-visible")
            rule.onNodeWithContentDescription("隐藏密码").performClick()
            probe.sample("密码", true, tag = "login-hidden-again")
            rule.onNodeWithText("验证码登录").performClick()
            field("验证码", "123456"); probe.sample("验证码", true, numeric = true)
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("导出加密备份").performScrollTo().performClick()
            field("备份密码", "public-backup-password"); probe.sample("备份密码", true)
            field("确认密码", "public-backup-password"); probe.sample("确认密码", true)
            passed = true
        } finally { probe.save("sensitive-input-flow.json", passed) }
    }
}
