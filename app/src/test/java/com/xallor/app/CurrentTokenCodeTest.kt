package com.xallor.app

import com.xallor.model.*
import com.xallor.vault.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class CurrentTokenCodeTest {
    private fun document(parameters: OtpParameters = OtpParameters(), id: String? = null, size: Int = 20): VaultDocument {
        val secret = SecretBytes("1234567890".repeat(7).take(size).toByteArray())
        return VaultDocument(listOf(TokenEntry("Example", "public-user", secret, parameters,
            id = id ?: java.util.UUID.randomUUID().toString())))
    }

    @Test fun activationUsesNewPeriodAtExactMillisecondBoundary() {
        document().use { doc ->
            val id = doc.entries.single().id
            // Independent RFC 4226 counters 1/2, mapped to RFC 6238 time steps.
            assertEquals("287082", currentTokenCode(doc, id, true, 59_999))
            assertEquals("359152", currentTokenCode(doc, id, true, 60_000))
            assertEquals("359152", currentTokenCode(doc, id, true, 60_999))
        }
    }

    @Test fun customPeriodAndEightDigitsAreUsedWithoutDefaultFallback() {
        document(OtpParameters(digits = 8, periodSeconds = 45)).use { doc ->
            val id = doc.entries.single().id
            assertEquals("94287082", currentTokenCode(doc, id, true, 89_999))
            assertEquals("37359152", currentTokenCode(doc, id, true, 90_000))
        }
    }

    @Test fun currentParametersWinOverAnEarlierEntryWithTheSameId() {
        document().use { old ->
            val id = old.entries.single().id
            document(OtpParameters(OtpAlgorithm.SHA256, 8), id, 32).use { current ->
                assertEquals("287082", currentTokenCode(old, id, true, 59_000))
                assertEquals("46119246", currentTokenCode(current, id, true, 59_000))
            }
        }
    }

    @Test fun deletedEntryCannotBeCopiedEvenWhileUndoKeepsItsSecret() {
        document().use { doc ->
            val id = doc.entries.single().id
            DeletionHistory.delete(doc, id, VaultTime(59_000, 1_000, "boot-test")).use { deleted ->
                assertNotNull(deleted.pendingUndo)
                assertNull(currentTokenCode(deleted, id, true, 59_000))
            }
        }
    }

    @Test fun unavailableVaultDoesNotTouchAClosedSecret() {
        val doc = document()
        val id = doc.entries.single().id
        doc.close()
        assertNull(currentTokenCode(doc, id, false, 59_000))
        assertNull(currentTokenCode(null, id, true, 59_000))
    }

    @Test fun missingIdDoesNotFallBackToAnotherToken() {
        document().use { doc -> assertNull(currentTokenCode(doc, "missing", true, 59_000)) }
    }

    @Test fun preEpochTimeIsRejectedAndLargeTimeDoesNotOverflow() {
        document(OtpParameters(digits = 8)).use { doc ->
            val id = doc.entries.single().id
            assertNull(currentTokenCode(doc, id, true, -1))
            assertEquals("84755224", currentTokenCode(doc, id, true, 0))
            assertEquals("65353130", currentTokenCode(doc, id, true, 20_000_000_000_000))
        }
    }
}
