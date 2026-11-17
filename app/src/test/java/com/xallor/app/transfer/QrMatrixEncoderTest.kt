package com.xallor.app.transfer

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.xallor.importer.OtpUri
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class QrMatrixEncoderTest {
    @Test fun `ordinary public credential is encoded without losing URI bytes`() {
        TokenEntry("GitHub", "public-test", SecretBytes(ByteArray(20) { 42 })).use { token ->
            val uri=OtpUri.export(token)
            val matrix=checkNotNull(QrMatrixEncoder.encode(uri))
            val pixels=IntArray(matrix.width*matrix.height) { i -> if(matrix[i%matrix.width,i/matrix.width]) -0x1000000 else -1 }
            val decoded=MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width,matrix.height,pixels))))
            assertEquals(uri,decoded.text)
        }
    }
    @Test fun `maximum legal labels remain exportable when QR cannot contain them`() {
        TokenEntry("测".repeat(256), "用".repeat(256), SecretBytes(ByteArray(20) { 42 })).use { token ->
            val uri=OtpUri.export(token)
            assertTrue(uri.length>6900)
            assertNull(QrMatrixEncoder.encode(uri))
            OtpUri.parse(uri).use { imported ->
                assertEquals(token.issuer,imported.issuer)
                assertEquals(token.accountLabel,imported.accountLabel)
            }
        }
    }
}
