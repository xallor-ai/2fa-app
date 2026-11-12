package com.xallor.app.backup

import android.content.ContentResolver
import android.net.Uri
import com.xallor.crypto.Envelope
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** SAF URI adapter. Only encrypted envelopes cross this boundary; no broad storage permission. */
class BackupDocuments(private val resolver: ContentResolver) {
    suspend fun read(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            val limit = Envelope.MAX_PLAINTEXT + 58
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
                if (count < 0) break
                out.write(buffer, 0, count)
                if (out.size() > limit) throw IOException("Backup exceeds size limit")
            }
            out.toByteArray()
        } ?: throw IOException("Cannot read backup")
    }

    suspend fun write(uri: Uri, encrypted: ByteArray) = withContext(Dispatchers.IO) {
        require(encrypted.size in 58..(Envelope.MAX_PLAINTEXT + 58))
        require(encrypted.take(4) == listOf<Byte>(0x58, 0x41, 0x4c, 0x45))
        resolver.openOutputStream(uri, "wt")?.use { output -> output.write(encrypted); output.flush() }
            ?: throw IOException("Cannot write backup")
        // Do not report success after a provider silently truncates or changes the file.
        val verified = read(uri)
        try { if (!verified.contentEquals(encrypted)) throw IOException("Backup verification failed") }
        finally { verified.fill(0) }
    }
}

data class RestoreRow(val id: String, val issuer: String, val account: String, val duplicate: Boolean)
