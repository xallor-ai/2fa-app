package com.xallor.app

import com.xallor.model.TokenEntry
import com.xallor.otp.Totp
import com.xallor.vault.ProfileMetadata
import com.xallor.vault.VaultDocument

/** Thread-confined presentation cache for one owned, read-only vault snapshot.
 * No secret copies or persistent state. The owner clears this before closing or
 * replacing the document. Clipboard activation always computes independently.
 */
internal class TokenRowCache(
    private val generate: (TokenEntry, Long) -> String = { token, time -> Totp.generate(token.secret, token.parameters, time) },
) {
    private var source: VaultDocument? = null
    private var rows: List<TokenRow> = emptyList()
    private var counters = LongArray(0)

    fun render(document: VaultDocument, epochSeconds: Long, checkpoint: () -> Unit = {}): List<TokenRow> {
        require(epochSeconds >= 0) { "Invalid time" }
        val sameSnapshot = source === document
        val nextCounters = LongArray(document.entries.size)
        val next = document.entries.mapIndexed { index, token ->
            checkpoint()
            val period = token.parameters.periodSeconds
            val counter = epochSeconds / period
            nextCounters[index] = counter
            val previous = if (sameSnapshot) rows[index] else null
            val code = if (previous != null && counters[index] == counter) previous.code else generate(token, epochSeconds)
            val remaining = Totp.remainingSeconds(period, epochSeconds)
            if (previous != null) {
                if (previous.code == code && previous.remaining == remaining) previous
                else previous.copy(code = code, remaining = remaining)
            } else {
                val automatic = ProfileMetadata.read(document, token)?.login
                TokenRow(token.id, token.issuer, token.accountAlias?.takeIf { it.isNotBlank() } ?: automatic ?: token.accountLabel,
                    code, remaining, period, token.groupId, token.accountLabel, automatic, token.iconId)
            }
        }
        // Commit only after every calculation succeeds. A failed refresh must not
        // associate old rows with a newer snapshot or advance its counters.
        checkpoint()
        source = document
        counters = nextCounters
        rows = next
        return next
    }

    fun clear() {
        source = null
        rows = emptyList()
        counters = LongArray(0)
    }
}
