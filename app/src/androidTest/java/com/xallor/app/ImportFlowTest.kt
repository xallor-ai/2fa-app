package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.google.zxing.*
import com.xallor.app.scanner.QrFrames
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.view.WindowManager
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap

/** Real UI/QR decoding/Keystore/file commit; fixture QR frames enter at the analyzer boundary. */
@RunWith(AndroidJUnit4::class)
class ImportFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    companion object { @JvmStatic @BeforeClass fun fixture() = BackupFlowTest.resetDedicatedDebugFixture() }
    private fun visible(text: String) = rule.waitUntil(15000) { rule.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    private fun model() = ViewModelProvider(rule.activity)[VaultViewModel::class.java]
    private fun page(index: Int, batch: Int = 42) = MigrationFixtures.page(index, batch)
    private fun scan(text: String, turn: Long? = null) {
        // Real ZXing raster decode before delivering the same callback used by camera frames.
        val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 720, 720)
        val pixels = ByteArray(720 * 720) { if (matrix[it % 720, it / 720]) 0 else 255.toByte() }
        val decoded = QrFrames.decode(pixels, 720, 720)
        pixels.fill(0)
        assertEquals(text, decoded)
        rule.runOnIdle { model().acceptScan(checkNotNull(decoded), turn ?: model().state.value.importGeneration) }
    }
    private fun begin() {
        val start=hasText("开始扫描") and hasClickAction()
        // Opening migration can await the encrypted journal on IO. A child text
        // node may exist before its merged clickable button is ready.
        rule.waitUntil(15000) {rule.onAllNodes(start).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
        rule.onNode(start).assertIsDisplayed().performClick()
        visible("已读取 0 / — 张")
    }
    private fun capture() {
        rule.onNodeWithText("预览导入").assertIsDisplayed()
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
        device.waitForIdle()
        Thread.sleep(500)
        try {
            val file = context.testEvidenceDirectory().resolve("import-preview.png")
            // Capture the rendered Compose root via PixelCopy instead of a stale display buffer.
            val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }
    @Test fun collectCancelDeduplicateCommitThenUseRealCamera() {
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("从 Google Authenticator 迁入").performClick()
        begin()
        val vault = context.noBackupFilesDir.resolve("vault-state/state.bin")
        val initial = vault.readBytes()
        val oldTurn = model().state.value.importGeneration
        scan(page(1)); scan(page(1))
        visible("已读取 1 / 2 张")
        scan(page(0, 43))
        rule.onNodeWithText("知道了").performClick()
        visible("已读取 1 / 2 张")
        rule.onNodeWithContentDescription("返回").performClick()
        assertArrayEquals(initial, vault.readBytes())
        begin()
        scan(page(0), oldTurn) // A cancelled analyzer callback cannot start a new batch.
        visible("已读取 0 / — 张")
        scan(page(0))
        val recreationTurn = model().state.value.importGeneration
        rule.activityRule.scenario.recreate()
        rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.runOnIdle {
            assertEquals(0, model().state.value.importReceived)
            assertTrue(model().state.value.importGeneration > recreationTurn)
            model().acceptScan(page(1), recreationTurn)
            assertNull(model().state.value.importRows)
        }
        assertArrayEquals(initial, vault.readBytes())
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("从 Google Authenticator 迁入").performClick()
        begin()
        scan(page(0)); scan(page(1))
        visible("预览导入")
        rule.onNodeWithText("可导入 2 · 重复 1 · 不支持 1").assertExists()
        rule.onNodeWithContentDescription("导入 GitHub duplicate").assertIsNotEnabled()
        capture()
        rule.onNodeWithContentDescription("返回").performClick()
        assertArrayEquals(initial, vault.readBytes())
        begin(); scan(page(1)); scan(page(0))
        visible("预览导入")
        rule.onNodeWithContentDescription("导入 GitHub second").performClick()
        rule.onNodeWithText("导入所选令牌").performClick()
        visible("已导入 1 个令牌")
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithText("first").assertExists()
        rule.onNodeWithText("second").assertDoesNotExist()
        val before = vault.readBytes()
        assertFalse(JournalTestFiles.ciphertext(context).contains("12345678901234567890"))
        rule.onNodeWithText("设置", useUnmergedTree = true).performClick()
        rule.onNodeWithText("从 Google Authenticator 迁入").performClick()
        begin(); scan(page(0)); scan(page(1))
        visible("预览导入")
        rule.onNodeWithText("可导入 1 · 重复 2 · 不支持 1").assertExists()
        assertArrayEquals(before, vault.readBytes())
        rule.onNodeWithText("导入所选令牌").performClick()
        visible("已导入 1 个令牌")
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithText("first").assertExists()
        rule.onNodeWithText("second").assertExists()
        rule.activityRule.scenario.recreate()
        visible("second")

        // Exercise the real OS permission dialog and receive actual emulator-camera frames.
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("扫码").performClick()
        rule.onNodeWithText("允许相机访问").performClick()
        SystemPermissionUi.choose("permission_deny_button")
        visible("允许相机访问")
        rule.onNodeWithText("允许相机访问").performClick()
        SystemPermissionUi.choose("permission_allow_foreground_only_button")
        rule.waitUntil(30000) { rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在取景")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("添加令牌").performClick()
        rule.onNodeWithText("扫码").performClick()
        rule.waitUntil(30000) { rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "正在取景")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        rule.onNodeWithContentDescription("返回").performClick()
    }
}
