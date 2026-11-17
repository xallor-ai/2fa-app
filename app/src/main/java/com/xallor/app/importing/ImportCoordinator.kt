package com.xallor.app.importing

import com.xallor.backup.BackupService
import com.xallor.backup.RestorePreview
import com.xallor.importer.ImportRow
import com.xallor.importer.MigrationSkip
import com.xallor.importer.PendingImport
import com.xallor.model.TokenEntry
import com.xallor.vault.VaultCodec
import com.xallor.vault.VaultDocument
import java.io.Closeable

internal data class ImportPreview(
    val generation: Long = 0,
    val google: Boolean = false,
    val received: Int = 0,
    val expected: Int = 0,
    val rows: List<ImportRow>? = null,
    val skipped: Map<MigrationSkip, Int> = emptyMap(),
)

/** Main-thread scan session. The unlocked host owns the vault; this owns only staged scans. */
internal class ImportCoordinator : Closeable {
    private var pending: PendingImport? = null
    var preview = ImportPreview(); private set

    fun begin(google: Boolean): ImportPreview {
        cancel()
        pending = PendingImport(google)
        preview = preview.copy(google = google)
        return preview
    }

    fun accept(text: String, generation: Long, existing: List<TokenEntry>): ImportPreview? {
        if (generation != preview.generation) return null
        val session = pending ?: return null
        session.accept(text)
        preview = preview.copy(received = session.received, expected = session.expected,
            rows = if (session.complete) session.rows(existing) else null, skipped = session.skipped)
        return preview
    }

    fun prepare(selected: Set<String>): PreparedImport {
        val session = checkNotNull(pending) { "Import is unavailable" }
        check(session.complete) { "Import is incomplete" }
        val allowed = preview.rows.orEmpty().filterNot { it.duplicate }.map { it.id }.toSet()
        require(selected.isNotEmpty() && allowed.containsAll(selected)) { "Invalid import selection" }
        val encoded = VaultDocument(session.copyTokens()).use(VaultCodec::encode)
        return PreparedImport(encoded, selected.toSet(), session.google, session.standardIssuerPrefix)
    }

    fun cancel(): ImportPreview {
        pending?.close()
        pending = null
        preview = ImportPreview(generation = preview.generation + 1, google = preview.google)
        return preview
    }

    override fun close() { cancel() }
}

/** Independent commit input. Cancellation of the scan cannot close the worker's material. */
internal class PreparedImport internal constructor(
    private val encoded: ByteArray,
    private val selected: Set<String>,
    val google: Boolean,
    val issuerPrefix: String?,
) : Closeable {
    private var closed = false
    @Synchronized fun merge(current: VaultDocument): RestorePreview {
        check(!closed) { "Prepared import is closed" }
        return VaultCodec.decode(encoded).use { BackupService.preview(current, it, selected) }
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        encoded.fill(0)
    }
    override fun toString() = "PreparedImport([REDACTED])"
}
