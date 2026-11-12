package com.xallor.app.transfer

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException

/** Non-exported, URI-granted PNGs only. Grants never bypass expiry or read-only checks. */
class ExpiringQrProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        // Do not prevent vault access if an OEM cannot supply the boot counter/cache.
        // Every subsequent image access still fails closed through files().
        runCatching { QrImageTransfer.startupCleanup(requireNotNull(context)) }
        return true
    }

    private fun <T> read(uri: Uri, action: (java.io.File) -> T): T {
        val app = requireNotNull(context)
        return try { QrImageTransfer.files(app).withLiveFile(QrImageTransfer.name(app, uri), action) }
        catch (error: FileNotFoundException) { throw error }
        catch (_: Exception) { throw FileNotFoundException("QR image unavailable") }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("QR images are read-only")
        return read(uri) { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
    }

    override fun getType(uri: Uri): String? = try { read(uri) { "image/png" } } catch (_: FileNotFoundException) { null }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
        try {
            read(uri) { file ->
                val columns = (projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
                    .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
                MatrixCursor(columns.toTypedArray(), 1).apply {
                    addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) "xallor-qr.png" else file.length() })
                }
            }
        } catch (_: FileNotFoundException) { null }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only provider")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")
}
