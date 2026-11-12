package com.xallor.otp

import com.xallor.model.OtpParameters
import com.xallor.model.SecretBytes
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 6238 with explicit epoch seconds: callers own clock and foreground lifecycle. */
object Totp {
    fun generate(secret: SecretBytes, parameters: OtpParameters, epochSeconds: Long): String {
        require(epochSeconds >= 0) { "Invalid time" }
        return secret.useBytes { bytes ->
            val counter = ByteBuffer.allocate(8).putLong(epochSeconds / parameters.periodSeconds).array()
            val mac = Mac.getInstance(parameters.algorithm.hmac)
            mac.init(SecretKeySpec(bytes, parameters.algorithm.hmac))
            val digest = mac.doFinal(counter)
            try {
                val offset = digest.last().toInt() and 15
                val binary = ((digest[offset].toInt() and 127) shl 24) or
                    ((digest[offset + 1].toInt() and 255) shl 16) or
                    ((digest[offset + 2].toInt() and 255) shl 8) or
                    (digest[offset + 3].toInt() and 255)
                val modulus = if (parameters.digits == 6) 1_000_000 else 100_000_000
                (binary % modulus).toString().padStart(parameters.digits, '0')
            } finally { digest.fill(0); counter.fill(0) }
        }
    }

    fun remainingSeconds(periodSeconds: Int, epochSeconds: Long): Int {
        require(periodSeconds in 1..86400 && epochSeconds >= 0) { "Invalid time parameters" }
        return periodSeconds - (epochSeconds % periodSeconds).toInt()
    }
}

