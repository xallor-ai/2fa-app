package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.security.DeviceVaultKey
import com.xallor.vault.*
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

abstract class UndoUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    protected fun visible(text: String) = rule.waitUntil(15000) { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    protected fun addFixture() {
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("粘贴 URI").performClick()
        // The form can exist in the unmerged tree while the dropdown popup still
        // owns merged accessibility. Wait for the actual editable surface; never
        // bypass it via an unmerged finder or retry a business submission.
        val editable=hasContentDescription("otpauth URI") and hasSetTextAction()
        rule.waitUntil(15000) {
            rule.onAllNodes(hasText("粘贴 URI") and hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired=false).isEmpty() &&
                rule.onAllNodes(editable).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1
        }
        val field=rule.onNode(editable).assertIsDisplayed().assertIsEnabled()
        field.performClick();field.assertIsFocused()
        field.performTextInput("otpauth://totp/GitHub:undo-user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=GitHub&algorithm=SHA256&digits=8&period=60")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick()
        visible("undo-user")
    }
    protected fun deleteFixture() {
        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithText("删除账号").performScrollTo().performClick()
        visible("撤销")
        rule.onNodeWithText("undo-user").assertDoesNotExist()
    }
    protected fun readVault(): VaultDocument {
        var key: ByteArray? = null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host, false) { key = it.getOrThrow() } }
        val owned = checkNotNull(key)
        try {
            return JournalTestFiles.read(context, owned)
        } finally { owned.fill(0) }
    }
}

@RunWith(AndroidJUnit4::class)
class PersistentUndoFlowTest : UndoUiTest() {
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }
    @Test fun recreationKeepsOriginalDeadlineAndExpiryRemovesSnapshot() {
        addFixture()
        val originalId = readVault().use { it.entries.single().id }
        deleteFixture()
        val operation = readVault().use { assertTrue(it.entries.isEmpty()); it.pendingUndo!!.operationId }
        rule.activityRule.scenario.recreate()
        visible("撤销")
        readVault().use { assertEquals(operation, it.pendingUndo!!.operationId) }
        rule.onNodeWithText("撤销").performClick()
        visible("undo-user")
        readVault().use {
            assertEquals(originalId, it.entries.single().id)
            assertEquals(8, it.entries.single().parameters.digits)
            assertEquals(60, it.entries.single().parameters.periodSeconds)
            assertNull(it.pendingUndo); assertTrue(it.deletions.isEmpty())
        }
        deleteFixture()
        rule.waitUntil(15000) { rule.onAllNodesWithText("撤销").fetchSemanticsNodes().isEmpty() }
        rule.waitUntil(5000) { readVault().use { it.pendingUndo == null } }
        readVault().use { assertTrue(it.entries.isEmpty()); assertEquals(originalId, it.deletions.single().tokenId) }
        rule.activityRule.scenario.recreate()
        rule.onNodeWithText("undo-user").assertDoesNotExist()
        rule.onNodeWithText("撤销").assertDoesNotExist()
    }
}

/** Seed public data before starting the independent driver; no timed action occurs during setup. */
@RunWith(AndroidJUnit4::class)
class UndoRestartPrepareTest : UndoUiTest() {
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }
    @Test fun seedBeforeExternalProcessDriver() {
        addFixture()
        val id = readVault().use { it.entries.single().id }
        context.getExternalFilesDir("test-evidence")!!.resolve("undo-token-id.txt").writeText(id)
        context.getExternalFilesDir("test-evidence")!!.resolve("undo-source-pid.txt").writeText(android.os.Process.myPid().toString())
    }
}

@RunWith(AndroidJUnit4::class)
class UndoRestartVerifyTest : UndoUiTest() {
    @Test fun restoredIdentityPersistsAfterExternalDriverUndo() {
        // The host driver force-stops/reopens the app and taps the real accessible Undo button.
        // Instrumentation starts AFTER that interaction, so its startup does not consume the window.
        // No fixture reset, clock injection or duration override. Production undo validates its deadline.
        val beforePid = context.getExternalFilesDir("test-evidence")!!.resolve("undo-source-pid.txt").readText().toInt()
        assertNotEquals(beforePid, android.os.Process.myPid())
        visible("undo-user")
        val id = context.getExternalFilesDir("test-evidence")!!.resolve("undo-token-id.txt").readText()
        readVault().use { assertEquals(id, it.entries.single().id); assertNull(it.pendingUndo); assertTrue(it.deletions.isEmpty()) }
    }
}
