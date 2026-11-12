package com.xallor.importer

import com.xallor.model.*
import kotlin.test.*

class DuplicateDetectorTest {
    @Test fun `identical names with different seeds retained and different names with same seed detected`() {
        val tokens = listOf(
            TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 1 })),
            TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 2 })),
            TokenEntry("Renamed", "other", SecretBytes(ByteArray(20) { 1 })),
            TokenEntry("GitHub", "alex", SecretBytes(ByteArray(20) { 1 }), OtpParameters(periodSeconds = 60)),
        )
        try {
            assertFalse(DuplicateDetector.sameCredential(tokens[0], tokens[1]))
            assertTrue(DuplicateDetector.sameCredential(tokens[0], tokens[2]))
            assertFalse(DuplicateDetector.sameCredential(tokens[0], tokens[3]))
        } finally { tokens.forEach { it.close() } }
    }
}
