package com.xallor.app

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.xallor.app.about.CommunityQrPanel
import com.xallor.app.about.saveCommunityImage
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real MediaStore and production panel with a public test QR, not a configured community join. */
@RunWith(AndroidJUnit4::class)
class CommunityImageSaveTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get() = context.contentResolver
    private val collection get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private fun ownedImages(): Set<Long> = resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?")
        putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("xallor-community-%"))
    }, null)!!.use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) }
    }
    private fun fixture(): Bitmap {
        val matrix = MultiFormatWriter().encode("https://example.com/xallor-community-test", BarcodeFormat.QR_CODE, 256, 256)
        return Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 256) for (x in 0 until 256) setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    @Test fun panelRetriesThenPublishesReadableQrWithoutStoragePermission() {
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE))
        val bitmap = fixture()
        val uri = AtomicReference<Uri?>()
        val calls = AtomicInteger()
        val before = ownedImages()
        try {
            rule.setContent {
                MaterialTheme { CommunityQrPanel(bitmap, "测试社区") { image ->
                    try {
                        uri.set(saveCommunityImage(resolver, image) { value, output ->
                            if (calls.incrementAndGet() == 1) throw IOException("Controlled write interruption")
                            value.compress(Bitmap.CompressFormat.PNG, 100, output)
                        })
                        true
                    } catch (_: IOException) { false }
                } }
            }
            rule.onNodeWithText("保存二维码").performClick()
            rule.waitUntil(10000) { rule.onAllNodesWithText("保存失败，请重试").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(before, ownedImages())
            rule.onNodeWithText("保存二维码").assertIsEnabled().performClick()
            rule.waitUntil(10000) { rule.onAllNodesWithText("已保存到相册").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("已保存到相册").assertIsNotEnabled()
            rule.onNodeWithText("保存失败，请重试").assertDoesNotExist()
            val saved = checkNotNull(uri.get())
            assertEquals(before + ContentUris.parseId(saved), ownedImages())
            resolver.query(saved, arrayOf(MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.RELATIVE_PATH), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)); assertEquals("image/png", it.getString(1)); assertEquals("Pictures/Xallor/", it.getString(2))
            }
            val decoded = resolver.openInputStream(saved)!!.use { BitmapFactory.decodeStream(it) }!!
            try {
                assertEquals(256, decoded.width); assertEquals(256, decoded.height)
                val pixels = IntArray(decoded.width * decoded.height)
                decoded.getPixels(pixels, 0, decoded.width, 0, 0, decoded.width, decoded.height)
                val result = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(decoded.width, decoded.height, pixels))))
                assertEquals("https://example.com/xallor-community-test", result.text)
            } finally { decoded.recycle() }
            assertEquals(2, calls.get())
            rule.waitForIdle()
            captureVisibleScreenshot(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()), context.testEvidenceDirectory().resolve("about-community-saved.png"))
            context.testEvidenceDirectory().resolve("community-save.json").writeText(JSONObject()
                .put("passed", true).put("realMediaStore", true).put("publicFixtureQrDecoded", true)
                .put("writeFailureInjected", true).put("failedRowRemoved", true).put("retryFromProductionPanel", true)
                .put("storagePermissionGranted", false).put("actualCommunityJoinVerified", false).toString(2))
        } finally {
            // Only test-created media rows, including an unexpected partial success.
            (ownedImages() - before).forEach { resolver.delete(ContentUris.withAppendedId(collection, it), null, null) }
            bitmap.recycle()
        }
        assertEquals(before, ownedImages())
    }
    @Test fun failedEncoderRemovesRealPendingRow() {
        val bitmap = fixture()
        val before = ownedImages()
        try {
            try {
                saveCommunityImage(resolver, bitmap) { _, output ->
                    assertEquals(1, (ownedImages() - before).size)
                    output.write(byteArrayOf(1, 2, 3)); false
                }
                fail("Expected failed encoding to be rejected")
            } catch (_: IOException) { }
            assertEquals(before, ownedImages())
        } finally {
            (ownedImages() - before).forEach { resolver.delete(ContentUris.withAppendedId(collection, it), null, null) }
            bitmap.recycle()
        }
    }
}
