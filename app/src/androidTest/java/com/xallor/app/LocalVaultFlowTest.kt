package com.xallor.app

import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import android.view.WindowManager
import android.graphics.BitmapFactory
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import com.xallor.model.OtpParameters
import com.xallor.model.SecretBytes
import com.xallor.otp.Totp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Installed APK, real Keystore, filesystem and UI. Uses public test secret only. */
@RunWith(AndroidJUnit4::class)
class LocalVaultFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private var clipboardObservations:ClipboardObservations?=null
    @After fun stopObservations() {clipboardObservations?.close();clipboardObservations=null}

    @Test fun addPersistEditTransferDeleteUndo() {
        rule.onNodeWithText("暂无令牌").assertExists()
        rule.onNodeWithContentDescription("搜索账号").assertExists()
        rule.onNodeWithText("未分组").assertExists()
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        // Explicit user choice: this test covers the application-lock-off flow.
        rule.onNodeWithContentDescription("应用锁").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("令牌", useUnmergedTree = true).performClick()
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("手动输入").performClick()
        rule.onNodeWithContentDescription("服务名称").performTextInput("GitHub")
        rule.onNodeWithContentDescription("账号名称").performTextInput("local-test-user")
        val secretField = rule.onNodeWithContentDescription("密钥")
        // Establish a real editing gesture before the physical-click gate;
        // performTextInput alone can leave the field focused while the IME is
        // still hidden on API 35 hardware-keyboard images.
        secretField.performClick().performTextInput("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        PhysicalClickReadiness(rule, "physical-click-local-first-save.json").click(
            rule.onNodeWithText("保存令牌"), scrollOnce = true, imePhase = PhysicalClickReadiness.ImePhase.EDITING)
        rule.awaitHomeToken("local-test-user")
        rule.onNodeWithText("GitHub").assertExists()
        rule.activityRule.scenario.recreate()
        rule.awaitHomeToken("local-test-user")

        rule.onNodeWithText("GitHub").performClick()
        rule.editDetailAccountAndSave("edited-user", "local")
        rule.awaitHomeToken("edited-user")
        val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        // A disposed form must dismiss the IME and return the floating navigation to the screen bottom.
        rule.waitUntil(10000) {
            rule.onNodeWithText("令牌", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.bottom > device.displayHeight * .85f
        }
        // Capture before clipboard operations so Android's clipboard overlay cannot obscure navigation.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        lateinit var model: VaultViewModel
        rule.activityRule.scenario.onActivity { model = ViewModelProvider(it)[VaultViewModel::class.java] }
        val copiedId = model.state.value.tokens.single().id
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.waitForIdle()
        try {
            val screenshot = context.testEvidenceDirectory().resolve("local-vault-flow.png")
            captureVisibleScreenshot(device,screenshot)
        } finally {
            rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        val codeNode = rule.onNode(hasContentDescription("点击复制", substring = true))
        rule.activityRule.scenario.onActivity {activity ->
            clipboardObservations=ClipboardObservations(activity.getSystemService(ClipboardManager::class.java),
                context.testEvidenceDirectory().resolve("clipboard-observations.json"))
        }
        fun assertClipboardFromWindow(before: Long, after: Long): String {
            assertTrue("Copy operation unexpectedly spanned a full period", after - before < 30_000)
            var copied = ""
            rule.activityRule.scenario.onActivity { activity ->
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                copied = clipboard.primaryClip!!.getItemAt(0).text.toString()
                clipboardObservations!!.sample("assert-code")
                val description=clipboard.primaryClipDescription
                assertNotNull("Clipboard description missing",description)
                assertNotNull("Clipboard description extras missing; see read-only observations",description!!.extras)
                assertTrue(description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            }
            SecretBytes("12345678901234567890".toByteArray()).use { secret ->
                val valid = (before / 1000..after / 1000).map { Totp.generate(secret, OtpParameters(), it) }.toSet()
                assertTrue("Clipboard must contain a code from the actual activation window", copied in valid)
            }
            return copied
        }
        val ordinaryStart = System.currentTimeMillis()
        codeNode.performClick()
        assertClipboardFromWindow(ordinaryStart, System.currentTimeMillis())

        // Controlled stale-render boundary: pause Compose frames, not the Android wall clock.
        // The retained accessibility action is the real installed UI callback and writes the
        // actual clipboard. This is distinct from the ordinary UI click above.
        rule.mainClock.autoAdvance = false
        val staleNode = codeNode.fetchSemanticsNode()
        val staleCode = staleNode.config[SemanticsProperties.Text].joinToString("") { it.text }.replace(" ", "")
        val staleAction = checkNotNull(staleNode.config[SemanticsActions.OnClick].action)
        var boundaryStart = 0L
        var boundaryEnd = 0L
        var boundaryCode = ""
        try {
            val nextPeriod = (System.currentTimeMillis() / 30_000 + 1) * 30_000
            android.os.SystemClock.sleep((nextPeriod + 100 - System.currentTimeMillis()).coerceAtLeast(0))
            boundaryStart = System.currentTimeMillis()
            rule.activityRule.scenario.onActivity { assertTrue(staleAction()) }
            boundaryEnd = System.currentTimeMillis()
            boundaryCode = assertClipboardFromWindow(boundaryStart, boundaryEnd)
            assertNotEquals("The retained card callback must not copy its old rendered value", staleCode, boundaryCode)
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        rule.onNodeWithText("GitHub").performClick()
        rule.onNodeWithContentDescription("迁移此账号").performClick()
        // QR bitmap is encoded off the UI thread; wait for the ready semantics node.
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("账号迁移二维码").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("账号迁移二维码").assertExists()
        rule.onNodeWithText("复制", useUnmergedTree = true).performClick()
        rule.onNodeWithText("已复制", useUnmergedTree = true).assertExists()
        var expectedUri = ""
        rule.activityRule.scenario.onActivity { activity ->
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            val uri = clipboard.primaryClip!!.getItemAt(0).text.toString()
            expectedUri = uri
            clipboardObservations!!.sample("assert-uri")
            assertTrue(uri.startsWith("otpauth://totp/GitHub%3Alocal-test-user?"))
            assertTrue(uri.contains("secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"))
            assertTrue(clipboard.primaryClipDescription!!.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
        }
        rule.onNodeWithContentDescription("账号迁移二维码").performClick()
        try {
            rule.waitUntil(10000) { rule.onAllNodesWithText("已复制二维码图片").fetchSemanticsNodes().isNotEmpty() }
        } catch (failure: Throwable) {
            val bounds = rule.onNodeWithContentDescription("账号迁移二维码").fetchSemanticsNode().boundsInWindow
            val diagnostic = org.json.JSONObject()
                .put("copyErrorVisible", rule.onAllNodesWithText("无法复制二维码图片").fetchSemanticsNodes().isNotEmpty())
                .put("imageTop", bounds.top).put("imageBottom", bounds.bottom)
                .put("displayHeight", device.displayHeight).put("contentsRecorded", false)
                .put("failureMetadata", device.executeShellCommand("logcat -d -s XallorClipboard:W"))
            context.testEvidenceDirectory().resolve("qr-copy-failure.json").writeText(diagnostic.toString(2))
            clipboardObservations!!.sample("qr-copy-failed")
            throw failure
        }
        rule.activityRule.scenario.onActivity { activity ->
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            val uri = clipboard.primaryClip!!.getItemAt(0).uri
            assertEquals("content", uri.scheme)
            assertEquals("image/png", activity.contentResolver.getType(uri))
            activity.contentResolver.openInputStream(uri)!!.use { input ->
                val image = BitmapFactory.decodeStream(input)
                assertEquals(720, image.width)
                assertEquals(720, image.height)
                val pixels = IntArray(image.width * image.height)
                image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                val source = com.google.zxing.RGBLuminanceSource(image.width, image.height, pixels)
                val decoded = com.google.zxing.MultiFormatReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
                assertEquals(expectedUri, decoded.text)
                image.recycle()
            }
        }
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(model.state.value.busy); assertFalse(model.state.value.locked)
            assertNotNull(model.codeForCopy(copiedId))
        }
        rule.onNodeWithText("删除账号").performScrollTo().assertIsDisplayed().performClick()
        rule.waitUntil(10000) { !model.state.value.busy && !model.state.value.locked && rule.onAllNodesWithText("暂无令牌").fetchSemanticsNodes().isNotEmpty() }
        rule.activityRule.scenario.onActivity { activity ->
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("public-copy-sentinel", "leave-this-unchanged"))
            // A detached Foundation action rejects before the App callback. Exercise the
            // actual App resolver after a live positive control, with availability isolated.
            assertFalse(model.state.value.busy); assertFalse(model.state.value.locked)
            assertTrue(model.state.value.tokens.none { it.id == copiedId })
            assertNotNull(model.state.value.undoOperation)
            assertNull(model.codeForCopy(copiedId))
            assertEquals("leave-this-unchanged", clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        rule.waitUntil(5000) { rule.onAllNodesWithText("撤销").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("撤销").performClick()
        rule.waitUntil(10000) { !model.state.value.busy && !model.state.value.locked && rule.onAllNodesWithText("edited-user").fetchSemanticsNodes().isNotEmpty() }
        rule.runOnIdle {
            assertFalse(model.state.value.busy); assertFalse(model.state.value.locked)
            assertEquals(copiedId, model.state.value.tokens.single().id)
            assertNotNull(model.codeForCopy(copiedId))
        }
        context.testEvidenceDirectory().resolve("token-copy.json").writeText(org.json.JSONObject()
            .put("passed", true).put("ordinaryUiClick", true).put("staleRenderBoundary", true)
            .put("realWallClock", true).put("boundaryStartMillis", boundaryStart).put("boundaryEndMillis", boundaryEnd)
            .put("publicOldCode", staleCode).put("publicCopiedCode", boundaryCode)
            .put("copyProofVersion", 2).put("guardBoundary", "live-app-entry").put("detachedReplayUsed", false)
            .put("liveCopyPositive", true).put("deletedCopyDenied", true).put("restoredCopyPositive", true)
            .put("deletedEntryGuardPreservedClipboard", true).put("undoAfterCopies", true)
            .put("applicationLock", false).toString(2))

        val disk = JournalTestFiles.ciphertext(context)
        assertFalse(disk.contains("local-test-user"))
        assertFalse(disk.contains("edited-user"))
        assertFalse(disk.contains("GEZDGNBV"))
        assertTrue(context.noBackupFilesDir.resolve("key-envelope.json").isFile)
    }
}
