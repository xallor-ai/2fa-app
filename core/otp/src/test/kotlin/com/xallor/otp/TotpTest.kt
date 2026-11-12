package com.xallor.otp

import com.xallor.model.*
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.*

class TotpTest {
    // RFC 6238 appendix B, all algorithms and timestamps including >32-bit epoch.
    private val vectors = listOf(
        Triple(59L, OtpAlgorithm.SHA1, "94287082"),
        Triple(59L, OtpAlgorithm.SHA256, "46119246"),
        Triple(59L, OtpAlgorithm.SHA512, "90693936"),
        Triple(1111111109L, OtpAlgorithm.SHA1, "07081804"),
        Triple(1111111109L, OtpAlgorithm.SHA256, "68084774"),
        Triple(1111111109L, OtpAlgorithm.SHA512, "25091201"),
        Triple(1111111111L, OtpAlgorithm.SHA1, "14050471"),
        Triple(1111111111L, OtpAlgorithm.SHA256, "67062674"),
        Triple(1111111111L, OtpAlgorithm.SHA512, "99943326"),
        Triple(1234567890L, OtpAlgorithm.SHA1, "89005924"),
        Triple(1234567890L, OtpAlgorithm.SHA256, "91819424"),
        Triple(1234567890L, OtpAlgorithm.SHA512, "93441116"),
        Triple(2000000000L, OtpAlgorithm.SHA1, "69279037"),
        Triple(2000000000L, OtpAlgorithm.SHA256, "90698825"),
        Triple(2000000000L, OtpAlgorithm.SHA512, "38618901"),
        Triple(20000000000L, OtpAlgorithm.SHA1, "65353130"),
        Triple(20000000000L, OtpAlgorithm.SHA256, "77737706"),
        Triple(20000000000L, OtpAlgorithm.SHA512, "47863826"),
    )

    @TestFactory fun rfc6238() = vectors.map { (time, algorithm, expected) ->
        dynamicTest("RFC6238 $algorithm t=$time") {
            val size = when (algorithm) { OtpAlgorithm.SHA1 -> 20; OtpAlgorithm.SHA256 -> 32; OtpAlgorithm.SHA512 -> 64 }
            SecretBytes("1234567890".repeat(7).take(size).toByteArray()).use {
                assertEquals(expected, Totp.generate(it, OtpParameters(algorithm, 8), time))
            }
        }
    }

    @Test fun `six digits retain leading zero and use custom period`() {
        SecretBytes("12345678901234567890".toByteArray()).use {
            assertEquals("287082", Totp.generate(it, OtpParameters(), 59))
            assertEquals("081804", Totp.generate(it, OtpParameters(), 1111111109))
            assertEquals(Totp.generate(it, OtpParameters(), 59), Totp.generate(it, OtpParameters(periodSeconds = 60), 119))
        }
    }

    @Test fun `period boundary resets remaining time without stale increment`() {
        assertEquals(30, Totp.remainingSeconds(30, 0))
        assertEquals(1, Totp.remainingSeconds(30, 29))
        assertEquals(30, Totp.remainingSeconds(30, 30))
        assertEquals(20, Totp.remainingSeconds(30, 20000000020))
        assertFailsWith<IllegalArgumentException> { Totp.remainingSeconds(0, 1) }
        assertFailsWith<IllegalArgumentException> { Totp.remainingSeconds(30, -1) }
    }

    @Test fun `invalid parameters and pre-epoch clock rejected`() {
        assertFailsWith<IllegalArgumentException> { OtpParameters(digits = 7) }
        assertFailsWith<IllegalArgumentException> { OtpParameters(periodSeconds = 0) }
        assertFailsWith<IllegalArgumentException> { OtpParameters(periodSeconds = 86401) }
        SecretBytes(ByteArray(20)).use {
            assertFailsWith<IllegalArgumentException> { Totp.generate(it, OtpParameters(), -1) }
        }
    }
}

