package com.xallor.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.transfer.QrImageTransfer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException

@RunWith(AndroidJUnit4::class)
class QrProviderTest {
    @Test fun actualProviderReadsPngAndMetadataButRejectsEveryWriteMode() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val uri = QrImageTransfer.create(app, bitmap)
        bitmap.recycle()
        try {
            assertEquals("image/png", app.contentResolver.getType(uri))
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); assertEquals("xallor-qr.png", it.getString(0)); assertTrue(it.getLong(1) > 0)
            }
            app.contentResolver.openInputStream(uri)!!.use {
                val image = BitmapFactory.decodeStream(it)
                assertEquals(16, image.width); assertEquals(16, image.height); image.recycle()
            }
            for (mode in listOf("w", "wt", "wa", "rw", "rwt")) {
                try { app.contentResolver.openFileDescriptor(uri, mode)?.close(); fail("Write mode accepted") }
                catch (_: FileNotFoundException) { }
            }
        } finally { QrImageTransfer.discard(app, uri) }
        assertNull(app.contentResolver.getType(uri))
    }

    @Test fun oldAndMalformedUrisCannotAccessOtherPrivateFiles() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val sentinel = app.cacheDir.resolve("provider-public-sentinel.txt").apply { writeText("public-sentinel") }
        try {
            for (path in listOf("/transfer/provider-public-sentinel.txt", "/qr/../provider-public-sentinel.txt",
                "/qr/%2e%2e%2fprovider-public-sentinel.txt", "/qr/invalid.png", "/qr/a.png?extend=30000")) {
                val uri = Uri.parse("content://${app.packageName}.files$path")
                assertNull(app.contentResolver.getType(uri))
                assertNull(app.contentResolver.query(uri, null, null, null, null))
                try { app.contentResolver.openInputStream(uri)?.close(); fail("Malformed URI accepted") }
                catch (_: FileNotFoundException) { }
            }
            assertEquals("public-sentinel", sentinel.readText())
        } finally { sentinel.delete() }
    }
}
