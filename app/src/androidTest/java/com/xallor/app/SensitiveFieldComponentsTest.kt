package com.xallor.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.runner.RunWith

/** Production fields at protected account routes, without pretending to log in to a backend. */
@RunWith(AndroidJUnit4::class)
class SensitiveFieldComponentsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun recoveryAndNewPasswordKeepProtectionWhenShown() {
        val probe = SensitiveImeProbe(rule, scroll = false)
        var label by mutableStateOf("恢复密钥")
        rule.setContent { XallorTheme { Column {
            var value by remember(label) { mutableStateOf("public-sensitive-fixture") }
            AccountField(label, value, { value = it }, secret = true)
        } } }
        var passed = false
        try {
            for (name in listOf("恢复密钥", "新密码")) {
                rule.runOnIdle { label = name }
                probe.sample(name, true)
                rule.onNodeWithContentDescription("显示密码").performClick()
                probe.sample(name, true, tag = "$name-visible")
                rule.onNodeWithContentDescription("隐藏密码").performClick()
            }
            passed = true
        } finally { probe.save("sensitive-components.json", passed) }
    }
}
