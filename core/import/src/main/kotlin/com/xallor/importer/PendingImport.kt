package com.xallor.importer

import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import java.io.Closeable
import java.security.MessageDigest
import java.util.Base64

data class ImportRow(val id: String, val issuer: String, val account: String, val duplicate: Boolean)

/** Owns scan results only in memory. Completion is not permission to persist anything. */
class PendingImport(val google: Boolean) : Closeable {
    private val batch = MigrationBatch()
    private var items: List<MigrationItem>? = null
    private var closed = false
    var received = 0; private set
    var expected = 0; private set
    var standardIssuerPrefix: String? = null; private set
    val complete get() = items != null
    val skipped get() = items.orEmpty().mapNotNull { it.skipped }.groupingBy { it }.eachCount()

    fun accept(text: String) {
        check(!closed) { "Import was cancelled" }
        if (complete) return
        if (google) {
            batch.add(GoogleMigration.parse(text))
            received = batch.received; expected = batch.expected
            if (batch.isComplete) items = batch.takeComplete()
        } else {
            val parsed = OtpUri.parseWithMetadata(text)
            standardIssuerPrefix = parsed.labelIssuer.takeIf { parsed.parameterIssuer != null }
            items = listOf(MigrationItem(parsed.token, null))
            received = 1; expected = 1
        }
    }

    fun rows(existing: List<TokenEntry>): List<ImportRow> {
        check(!closed && complete) { "Import is incomplete" }
        // Narrow comparisons by a transient digest, then compare the actual credentials.
        // This avoids scanning the entire vault for every page item; no index is persisted.
        val seen = mutableMapOf<String, MutableList<TokenEntry>>()
        fun duplicate(token: TokenEntry): Boolean {
            val digest = token.secret.useBytes { MessageDigest.getInstance("SHA-256").digest(it) }
            val hash = try { Base64.getEncoder().encodeToString(digest) } finally { digest.fill(0) }
            val key = "${token.parameters.algorithm}:${token.parameters.digits}:${token.parameters.periodSeconds}:$hash"
            val bucket = seen.getOrPut(key) { mutableListOf() }
            val duplicate = bucket.any { DuplicateDetector.sameCredential(it, token) }
            if (!duplicate) bucket += token
            return duplicate
        }
        existing.forEach { duplicate(it) }
        return items.orEmpty().mapNotNull { it.token }.map { token ->
            ImportRow(token.id, token.issuer, token.displayAccount, duplicate(token))
        }
    }

    /** Caller owns all returned copies, including when the original session is later cancelled. */
    fun copyTokens(): List<TokenEntry> {
        check(!closed && complete) { "Import is incomplete" }
        val copies = mutableListOf<TokenEntry>()
        try {
            items.orEmpty().mapNotNull { it.token }.forEach { token ->
                token.secret.useBytes { bytes -> copies += TokenEntry(token.issuer, token.accountLabel, SecretBytes(bytes), token.parameters, token.id) }
            }
            return copies
        } catch (error: Exception) { copies.forEach { it.close() }; throw error }
    }

    override fun close() {
        closed = true; batch.close(); items?.forEach { it.close() }; items = null
        received = 0; expected = 0; standardIssuerPrefix = null
    }
}
