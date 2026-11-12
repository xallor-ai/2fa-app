package com.xallor.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.*
import com.xallor.app.scanner.QrFrames
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QrFramesTest {
    @Test fun decodesRotatedQrAndRejectsEmptyOrOversizedFrames() {
        val text = "otpauth://totp/Test:user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Test"
        val size = 480
        val matrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val rotated = ByteArray(size * size) { i -> if (matrix[i / size, size - 1 - i % size]) 0 else 255.toByte() }
        try { assertEquals(text, QrFrames.decode(rotated, size, size)) } finally { rotated.fill(0) }
        assertNull(QrFrames.decode(ByteArray(10000) { 255.toByte() }, 100, 100))
        assertNull(QrFrames.decode(byteArrayOf(), 0, 1))
        assertNull(QrFrames.decode(byteArrayOf(), Int.MAX_VALUE, Int.MAX_VALUE))
        assertNull(QrFrames.decode(byteArrayOf(1), 480, 480))
    }
}
