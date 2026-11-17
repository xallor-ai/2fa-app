package com.xallor.app.backup

import com.xallor.vault.VaultCodec
import com.xallor.vault.VaultDocument
import java.io.Closeable

/**
 * Owns pending SAF export/import material, never the unlocked vault or its key.
 * accept methods consume their argument on both success and stale rejection; copy/take
 * methods transfer independent ownership to the caller. close resets this reusable session.
 * Platform I/O, authentication and committing a replacement remain host responsibilities.
 */
internal class BackupRecoveryCoordinator : Closeable {
    private var exported: ByteArray? = null
    private var encrypted: ByteArray? = null
    private var preview: VaultDocument? = null
    @Volatile var generation = 0L; private set

    @Synchronized fun stageExport(bytes: ByteArray) {
        exported?.fill(0)
        exported = bytes
    }
    @Synchronized fun takeExport(): ByteArray? = exported.also { exported = null }

    @Synchronized fun acceptFile(turn: Long, bytes: ByteArray): Boolean {
        if (turn != generation) { bytes.fill(0); return false }
        encrypted?.fill(0)
        encrypted = bytes
        return true
    }
    @Synchronized fun copyEncrypted(): ByteArray? = encrypted?.copyOf()

    @Synchronized fun acceptPreview(turn: Long, document: VaultDocument): Boolean {
        if (turn != generation) { document.close(); return false }
        preview?.close()
        preview = document
        return true
    }
    @Synchronized fun copyPreview(): VaultDocument? = preview?.copyOwned()
    @Synchronized fun encodePreview(): ByteArray? = preview?.let(VaultCodec::encode)
    @Synchronized fun clearPreview() { preview?.close(); preview = null }

    @Synchronized fun cancelRestore() {
        generation++
        encrypted?.fill(0)
        encrypted = null
        clearPreview()
    }
    @Synchronized override fun close() {
        cancelRestore()
        exported?.fill(0)
        exported = null
    }
    override fun toString() = "BackupRecoveryCoordinator([REDACTED])"
}
