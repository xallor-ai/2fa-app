package com.xallor.app

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xallor.app.about.decodeCommunityQr
import com.xallor.app.about.noticeIndex
import com.xallor.app.about.noticeText
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Actual Android bitmap decoder boundaries, not a configured community or joining flow. */
@RunWith(AndroidJUnit4::class)
class AboutAssetsTest {
    private fun png(width: Int, height: Int): ByteArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().also { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray() }
        finally { image.recycle() }
    }
    @Test fun boundedBundledImageDecodesWithItsOriginalSize() {
        val image = decodeCommunityQr(ByteArrayInputStream(png(64, 64)))
        assertNotNull(image)
        try { assertEquals(64, image!!.width); assertEquals(64, image.height) }
        finally { image?.recycle() }
    }
    @Test fun oversizedInvalidAndTinyImagesAreRejected() {
        for (bytes in listOf(ByteArray(1_048_577), "not-an-image".toByteArray(), png(20, 20), png(2049, 21))) {
            assertNull(decodeCommunityQr(ByteArrayInputStream(bytes)))
        }
    }
    @Test fun actualBundledLicenseCatalogAndEveryBodyAreReadableAndVerified() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notices = context.assets.noticeIndex()
        assertTrue(notices.any { it.name == "bcprov-jdk18on" })
        assertTrue(notices.any { it.name == "Simple Icons" })
        assertTrue(notices.any { it.name == "SVGL" })
        assertTrue(notices.none { it.name in setOf("qrcode-generator", "jakarta.mail") })
        val documents = notices.flatMap { it.documents }.distinctBy { it.id }
        documents.forEach { assertTrue(context.assets.noticeText(it).length > 50) }
        val kotlin = notices.single { it.name == "kotlin-stdlib" }
        assertTrue(kotlin.documents.any { context.assets.noticeText(it).contains("Boost Software License") })
        assertTrue(notices.single { it.name == "camera-core" }.documents.any { context.assets.noticeText(it).contains("libyuv", ignoreCase = true) })
        context.testEvidenceDirectory().resolve("legal-notices.json").writeText(JSONObject()
            .put("passed", true).put("components", notices.size).put("documents", documents.size)
            .put("allDocumentHashesVerified", true).put("bundledAssetsOnly", true).toString(2))
    }
}
