package com.xallor.app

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

/** Separate instrumentation after host force-stop, with the same real backend and owned PIN. */
@RunWith(AndroidJUnit4::class)
class RecoveryAccountResumeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun newProcessReopensRecoveredAccountAndUploadsAnotherToken() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = JSONObject(context.testEvidenceDirectory().resolve("recovery-account.json").readText())
        assertNotEquals(previous.getInt("pid"), android.os.Process.myPid())
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selector = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
        val pin = device.wait(Until.findObject(selector), 20000)
        assertNotNull(pin); pin!!.text = "123456"; device.pressEnter()
        assertTrue(device.wait(Until.gone(selector), 20000))
        lateinit var model: VaultViewModel
        rule.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VaultViewModel::class.java] }
        RecoveryAccountChecks(context, rule) { model }.afterRestart()
        assertEquals(previous.getString("selected"), VaultLocations(context.noBackupFilesDir.toPath()).current().directory.fileName.toString())
        assertEquals(previous.getString("accountId"), model.accounts.state.value.info!!.scope.accountId)
        assertTrue(model.state.value.appLock); assertFalse(model.state.value.locked)
        val old = previous.getJSONObject("oldFiles")
        assertEquals(old.keys().asSequence().associateWith { old.getString(it) }, RecoveryAccountChecks.oldSnapshot(context.noBackupFilesDir))
        context.testEvidenceDirectory().resolve("recovery-account-resume.json").writeText(JSONObject()
            .put("passed", true).put("differentProcess", true).put("systemPin", true)
            .put("sameAccount", true).put("newTokenUploaded", true).put("oldFilesUnchanged", true).toString())
    }
}
