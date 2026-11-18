package com.xallor.app

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.vault.VaultDocument
import com.xallor.model.OtpAlgorithm
import com.xallor.model.OtpParameters
import com.xallor.model.SecretBytes
import com.xallor.otp.Base32
import com.xallor.otp.Totp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** Only public debug fixtures; real system PIN, production clock, filesystem and lifecycle. */
abstract class LockedUndoUi {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    protected val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    protected val evidence get() = context.testEvidenceDirectory()
    protected lateinit var model: VaultViewModel
    @Before fun attachModel() { rule.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VaultViewModel::class.java] } }
    protected val pinSelector get() = By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
    protected var pins = 0
    protected fun pin() {
        val input = device.wait(Until.findObject(pinSelector), 15000)
        assertNotNull("Actual system PIN input required", input)
        input!!.text = "123456"; device.pressEnter()
        assertTrue(device.wait(Until.gone(pinSelector), 15000)); pins++
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 15000))
    }
    protected fun visible(text: String) = rule.waitUntil(15000) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    protected fun launch() = context.startActivity(context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    // Read-only inspection of the actual loaded document. No clock/policy injection or key extraction.
    protected fun <T> inspect(read: (VaultDocument?) -> T): T = rule.runOnIdle {
        val field = VaultViewModel::class.java.getDeclaredField("document").apply { isAccessible = true }
        read(field.get(model) as VaultDocument?)
    }
    protected fun seedProtectedWindowPair(): Pair<String,String> {
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("粘贴 URI").performClick(); pin()
        val editable = hasContentDescription("otpauth URI") and hasSetTextAction()
        rule.waitUntil(15000) { rule.onAllNodes(editable).fetchSemanticsNodes(atLeastOneRootRequired=false).size==1 }
        val input=rule.onNode(editable).assertIsDisplayed();input.performClick();input.assertIsFocused()
        input.performTextInput("otpauth://totp/GitHub:lock-undo-user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=GitHub&algorithm=SHA256&digits=8&period=60")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick(); rule.awaitHomeToken("lock-undo-user")
        val id = model.state.value.tokens.single().id
        rule.onNodeWithContentDescription("添加令牌").performClick(); rule.onNodeWithText("手动输入").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("服务名称").fetchSemanticsNodes().size==1 }
        rule.onNodeWithContentDescription("服务名称").performTextInput("Notion")
        rule.onNodeWithContentDescription("账号名称").performTextInput("lock-survivor")
        rule.onNodeWithContentDescription("密钥").performTextInput("JBSWY3DPEHPK3PXP")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick(); rule.awaitHomeToken("lock-survivor")
        return id to model.state.value.tokens.single { it.account=="lock-survivor" }.id
    }
    protected fun assertOriginalProtectedPair(id: String,survivor: String) {
        rule.awaitHomeToken("lock-undo-user")
        inspect {
            val doc=checkNotNull(it);assertEquals(2,doc.entries.size)
            val restored=doc.entries.single { entry->entry.id==id }
            assertEquals("GitHub",restored.issuer);assertEquals("lock-undo-user",restored.accountLabel)
            assertEquals(OtpAlgorithm.SHA256,restored.parameters.algorithm)
            assertEquals(8,restored.parameters.digits);assertEquals(60,restored.parameters.periodSeconds)
            assertNull(restored.accountAlias);assertNull(restored.groupId);assertNull(restored.iconId)
            restored.secret.useBytes { bytes->assertTrue("The restored public credential must be unchanged",bytes.contentEquals("12345678901234567890".toByteArray())) }
            assertEquals(survivor,doc.entries.single { entry->entry.id!=id }.id)
            assertNull(doc.pendingUndo);assertTrue(doc.deletions.isEmpty())
        }
        rule.onNodeWithText("撤销").assertDoesNotExist()
    }

    protected fun assertFinalDeletion(id: String, operation: String, survivorId: String, completed: () -> Boolean = { true }) {
        rule.waitUntil(15000) { completed() && !model.state.value.locked && !model.state.value.busy && inspect { it != null && it.pendingUndo == null } }
        inspect {
            val doc = checkNotNull(it)
            val survivor = doc.entries.single()
            assertEquals(survivorId, survivor.id); assertEquals("Notion", survivor.issuer)
            assertEquals("lock-survivor", survivor.accountLabel)
            assertEquals(6, survivor.parameters.digits); assertEquals(30, survivor.parameters.periodSeconds)
            assertNull(doc.pendingUndo)
            assertEquals(id, doc.deletions.single().tokenId)
            assertEquals(operation, doc.deletions.single().operationId)
        }
        rule.onNodeWithText("lock-undo-user").assertDoesNotExist()
        rule.onNodeWithText("撤销").assertDoesNotExist()
        rule.onNodeWithText("lock-survivor").assertExists()
    }
}

@RunWith(AndroidJUnit4::class)
class LockedUndoFlowTest : LockedUndoUi() {
    companion object {
        @JvmStatic @BeforeClass fun fixture() {
            BackupFlowTest.resetDedicatedDebugFixture()
            val app = InstrumentationRegistry.getInstrumentation().targetContext
            check(app.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            check(app.getSharedPreferences("preferences", 0).edit().putBoolean("app_lock", true).commit())
        }
    }

    @Test fun lockClosesUndoSnapshotAndOriginalWindowExpiresWhileAway() {
        var passed = false; var phase = "create"; var started = 0L; var observed = 0L
        var callbacksStarted = 0L; var callbacksEnded = 0L
        var liveCopyPositive = false; var lockedCopyDenied = false; var lockedUndoDenied = false
        var expiredNoopCompleted = false
        try {
            rule.onNodeWithContentDescription("添加令牌").performClick()
            rule.onNodeWithText("手动输入").performClick(); pin()
            rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("服务名称").fetchSemanticsNodes().size == 1 }
            rule.onNodeWithContentDescription("服务名称").performTextInput("GitHub")
            rule.onNodeWithContentDescription("账号名称").performTextInput("lock-undo-user")
            rule.onNodeWithContentDescription("密钥").performTextInput("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            rule.onNodeWithText("保存令牌").performScrollTo().performClick(); rule.awaitHomeToken("lock-undo-user")
            val id = model.state.value.tokens.single().id
            rule.onNodeWithContentDescription("添加令牌").performClick()
            rule.onNodeWithText("手动输入").performClick()
            rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("服务名称").fetchSemanticsNodes().size == 1 }
            rule.onNodeWithContentDescription("服务名称").performTextInput("Notion")
            rule.onNodeWithContentDescription("账号名称").performTextInput("lock-survivor")
            rule.onNodeWithContentDescription("密钥").performTextInput("JBSWY3DPEHPK3PXP")
            rule.onNodeWithText("保存令牌").performScrollTo().performClick(); rule.awaitHomeToken("lock-survivor")
            val survivorId = model.state.value.tokens.single { it.account == "lock-survivor" }.id
            val liveCode = hasContentDescription("Notion", substring = true) and hasContentDescription("点击复制", substring = true)
            // An attached UI click proves publication; the same live App resolver is
            // checked before and after locking without replaying detached Foundation nodes.
            rule.runOnIdle {
                assertFalse(model.state.value.busy); assertFalse(model.state.value.locked)
                assertNotNull(model.codeForCopy(survivorId)); liveCopyPositive = true
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("locked-undo-control", "public-not-a-code"))
            }
            val beforeCopy = System.currentTimeMillis()
            rule.onNode(liveCode).performClick()
            val afterCopy = System.currentTimeMillis()
            rule.runOnIdle {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val before = beforeCopy; val after = afterCopy
                assertTrue(after >= before && after - before < 30000)
                val clip = clipboard.primaryClip!!
                val bytes = Base32.decode("JBSWY3DPEHPK3PXP")
                try {
                    SecretBytes(bytes).use { secret ->
                        val valid = setOf(Totp.generate(secret, OtpParameters(), before / 1000), Totp.generate(secret, OtpParameters(), after / 1000))
                        assertTrue("Control must replace the sentinel with this Notion fixture's current code", clip.getItemAt(0).text.toString() in valid)
                    }
                } finally { bytes.fill(0) }
                assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            }
            rule.onNodeWithText("GitHub").performClick()
            rule.onNodeWithText("删除账号").performScrollTo().performClick(); visible("撤销")
            val operation = checkNotNull(model.state.value.undoOperation)
            val retainedSecret = inspect {
                val pending = checkNotNull(it?.pendingUndo)
                assertEquals(operation, pending.operationId); assertEquals(id, pending.token.id)
                started = pending.startedElapsedMillis
                pending.token.secret
            }
            val cipher = context.noBackupFilesDir.resolve("vault-state/state.bin")
            val beforeLock = cipher.readBytes()
            rule.runOnIdle { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("locked-undo-probe", "public-lock-sentinel")) }
            phase = "locked"
            device.pressHome()
            rule.waitUntil(10000) { model.state.value.locked }
            assertTrue("Test must leave before the original undo deadline", SystemClock.elapsedRealtime() < started + 10000)
            var callbackCalled = false
            rule.runOnIdle {
                assertTrue(model.state.value.tokens.isEmpty()); assertTrue(model.state.value.groups.isEmpty())
                assertNull(model.state.value.undoOperation); assertEquals(0L, model.state.value.undoRemainingMillis)
                assertThrows(IllegalStateException::class.java) { retainedSecret.useBytes { fail("Locked snapshot must be closed") } }
                callbacksStarted = SystemClock.elapsedRealtime()
                assertTrue("Locked callbacks must execute before the original deadline", callbacksStarted < started + 10000)
                assertNull(model.codeForCopy(survivorId)); lockedCopyDenied = true
                model.undo(operation) { callbackCalled = true }
                assertFalse(callbackCalled); lockedUndoDenied = true
                callbacksEnded = SystemClock.elapsedRealtime()
                assertTrue("Locked callback execution must not cross the original deadline", callbacksEnded < started + 10000)
            }
            inspect { assertNull(it) }
            assertFalse(callbackCalled); assertArrayEquals(beforeLock, cipher.readBytes())
            // Real elapsed time consumes the original ten seconds; never extend the product window.
            SystemClock.sleep((started + 10100 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            observed = SystemClock.elapsedRealtime(); assertTrue(observed >= started + 10000)
            assertArrayEquals(beforeLock, cipher.readBytes())
            phase = "cancel-unlock"; launch()
            assertNotNull(device.wait(Until.findObject(pinSelector), 15000)); device.pressBack()
            if (!device.wait(Until.gone(pinSelector), 1500)) device.pressBack()
            assertTrue(device.wait(Until.gone(pinSelector), 10000)); visible("解锁已取消或不可用")
            rule.onNodeWithText("知道了").performClick(); rule.onNodeWithText("撤销").assertDoesNotExist()
            assertTrue(model.state.value.locked); assertArrayEquals(beforeLock, cipher.readBytes())
            rule.runOnIdle {
                // A foreground but still locked app avoids background clipboard access
                // restrictions masking a copy regression.
                assertTrue(model.state.value.locked); assertFalse(model.state.value.busy)
                assertNull(model.codeForCopy(survivorId))
                assertTrue("Locked App entry must preserve the public probe", context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() == "public-lock-sentinel")
            }
            phase = "unlock-expired"; rule.onNodeWithText("解锁").performClick(); pin()
            assertFinalDeletion(id, operation, survivorId)
            // Completion of an expired App request is a successful no-op, not restoration.
            rule.runOnIdle {
                assertFalse(model.state.value.busy); assertFalse(model.state.value.locked)
                model.undo(operation) { expiredNoopCompleted = true }
            }
            assertFinalDeletion(id, operation, survivorId) { expiredNoopCompleted }
            assertNull(model.state.value.error)
            evidence.resolve("locked-undo-state.json").writeText(JSONObject().put("id", id).put("operation", operation)
                .put("survivorId", survivorId)
                .put("pid", android.os.Process.myPid()).put("startedElapsed", started).toString(2))
            passed = true; phase = "complete"
        } finally {
            evidence.resolve("locked-undo.json").writeText(JSONObject().put("passed", passed).put("phase", phase)
                .put("windowProofVersion", 2).put("guardBoundary", "live-app-entry").put("detachedReplayUsed", false)
                .put("liveCopyPositive", liveCopyPositive).put("lockedCopyDenied", lockedCopyDenied).put("lockedUndoDenied", lockedUndoDenied)
                .put("expiredNoopCompleted", expiredNoopCompleted)
                .put("lockedCallbacksStartedElapsed", callbacksStarted).put("lockedCallbacksEndedElapsed", callbacksEnded)
                .put("systemPins", pins).put("originalStartedElapsed", started).put("observedAfterDeadlineElapsed", observed)
                .put("contentsRecorded", false).toString(2))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class LockedUndoResumeTest : LockedUndoUi() {
    @Test fun newProcessProtectedVaultKeepsExpiredDeletionFinal() {
        val fixture = JSONObject(evidence.resolve("locked-undo-state.json").readText())
        val previous = fixture.getInt("pid")
        assertNotEquals(previous, android.os.Process.myPid())
        pin(); assertFinalDeletion(fixture.getString("id"), fixture.getString("operation"), fixture.getString("survivorId"))
        assertTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        evidence.resolve("locked-undo-resume.json").writeText(JSONObject().put("passed", true)
            .put("previousPid", previous).put("pid", android.os.Process.myPid()).put("systemPins", pins)
            .put("originalStartedElapsed", fixture.getLong("startedElapsed")).put("contentsRecorded", false).toString(2))
    }
}
