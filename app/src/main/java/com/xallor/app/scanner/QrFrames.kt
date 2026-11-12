package com.xallor.app.scanner

import androidx.camera.core.ImageProxy
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.xallor.importer.OtpUri

object QrFrames {
    /** Copy the Y plane respecting padding/pixel stride. No image leaves the process. */
    fun decode(image: ImageProxy): String? {
        if (image.width <= 0 || image.height <= 0 || image.width.toLong() * image.height > 4_000_000) return null
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer.duplicate()
        val start = buffer.position()
        val luminance = ByteArray(image.width * image.height)
        try {
            for (y in 0 until image.height) for (x in 0 until image.width) {
                val offset = start + y * plane.rowStride + x * plane.pixelStride
                if (offset >= buffer.limit()) return null
                luminance[y * image.width + x] = buffer.get(offset)
            }
            return decode(luminance, image.width, image.height)
        } finally { luminance.fill(0) }
    }

    fun decode(luminance: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || width.toLong() * height > 4_000_000 || luminance.size.toLong() != width.toLong() * height) return null
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        val reader = MultiFormatReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
                .text.takeIf { it.length <= OtpUri.MAX_URI_LENGTH }
        } catch (_: ReaderException) { null } finally { reader.reset() }
    }
}
