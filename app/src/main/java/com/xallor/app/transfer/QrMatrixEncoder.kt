package com.xallor.app.transfer

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix

/** Capacity failure must not prevent exporting the complete URI. No payload in errors/logs. */
internal object QrMatrixEncoder {
    // QR version 40-L has a bounded byte capacity. Keep the conservative byte
    // guard explicit so Android/JVM ZXing versions cannot disagree by accepting
    // a payload that another client cannot render or scan.
    private const val MAX_BYTE_PAYLOAD = 2953
    fun encode(uri: String): BitMatrix? {
        if (uri.toByteArray(Charsets.UTF_8).size > MAX_BYTE_PAYLOAD) return null
        return try {
        MultiFormatWriter().encode(uri, BarcodeFormat.QR_CODE, 720, 720,
            mapOf(EncodeHintType.MARGIN to 4))
        } catch (_: WriterException) { null }
    }
}
