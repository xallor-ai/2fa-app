package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountLocalCodec
import com.xallor.app.security.DeviceVaultKey
import com.xallor.vault.EncryptedFileStore
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Invoked in a separate instrumentation process after the script force-stops the UI test process. */
@RunWith(AndroidJUnit4::class)
class AccountResumeFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    @Test fun newProcessRestoresAccountAndDecryptsPreviouslySealedData() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val directory=context.testEvidenceDirectory()
        val fixture=Json.parseToJsonElement(directory.resolve("account-resume-fixture.json").readText()).jsonObject
        assertNotEquals(fixture.getValue("pid").jsonPrimitive.int,android.os.Process.myPid())
        // Cold launch opens the encrypted journal on IO before navigation is
        // composed. Compose idleness alone does not wait for that work.
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("设置",useUnmergedTree=true)
                .fetchSemanticsNodes(atLeastOneRootRequired=false).size == 1
        }
        rule.onNodeWithText("设置",useUnmergedTree=true).performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithText("UI Registered").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("UI Registered").performClick()
        rule.onNodeWithText("退出登录").assertExists()
        rule.onNodeWithContentDescription("账号同步").assertIsOff()
        var rawKey: ByteArray?=null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host,false) { rawKey=it.getOrThrow() } }
        val key=checkNotNull(rawKey)
        try {
            EncryptedFileStore(context.noBackupFilesDir.resolve("account.bin").toPath(),key,"xallor:account-local:v1").use { store ->
                val bytes=checkNotNull(store.read())
                try { AccountLocalCodec.decode(bytes).use { state ->
                    assertEquals("ui-register@example.test",state.session!!.account.email)
                    assertEquals(2L,state.session!!.account.keyRevision)
                    assertNotNull(state.recovery)
                    assertArrayEquals("UI account persisted root".toByteArray(),state.root!!.openSnapshot(
                        java.util.Base64.getUrlDecoder().decode(fixture.getValue("snapshot").jsonPrimitive.content),1,1))
                } } finally { bytes.fill(0) }
            }
        } finally { key.fill(0) }
        directory.resolve("account-resume.json").writeText(buildJsonObject {
            put("passed",true); put("differentProcess",true); put("pid",android.os.Process.myPid()); put("encryptedRootRestored",true)
        }.toString())
    }
}
