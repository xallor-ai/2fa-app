package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.sync.VaultLocations
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** The host must force-stop between the initial recovery test and this invocation. */
@RunWith(AndroidJUnit4::class)
class KeyRecoveryResumeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun newProcessUnlocksSelectedReplacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = JSONObject(context.testEvidenceDirectory().resolve("key-recovery.json").readText())
        assertNotEquals(previous.getInt("pid"), android.os.Process.myPid())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
        val pin = device.wait(Until.findObject(selector), 20000)
        assertNotNull(pin); pin!!.text = "123456"; device.pressEnter()
        assertTrue(device.wait(Until.gone(selector), 20000))
        rule.awaitHomeToken("recovered-alias")
        rule.onNodeWithText("unavailable-original").assertDoesNotExist()
        assertNotEquals(context.noBackupFilesDir.toPath(), VaultLocations(context.noBackupFilesDir.toPath()).current().directory)
        rule.activityRule.scenario.onActivity {
            val model = ViewModelProvider(it)[VaultViewModel::class.java]
            assertTrue(model.state.value.appLock); assertFalse(model.state.value.locked)
            assertEquals(1, model.state.value.tokens.size)
            assertFalse(model.accounts.state.value.unlocked); assertNull(model.accounts.state.value.info)
        }
        context.testEvidenceDirectory().resolve("key-recovery-resume.json").writeText(JSONObject()
            .put("passed", true).put("differentProcess", true).put("systemPin", true).toString())
    }
}
