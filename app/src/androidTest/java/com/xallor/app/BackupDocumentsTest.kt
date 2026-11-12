package com.xallor.app

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.backup.BackupDocuments
import com.xallor.backup.BackupService
import com.xallor.crypto.Envelope
import com.xallor.vault.VaultDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupDocumentsTest {
    @Test fun realContentUriRoundTripsEncryptedBackup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = context.cacheDir.resolve("test-document-fixtures").apply { mkdirs() }
        val file = directory.resolve("${UUID.randomUUID()}.xallor")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.test-fixtures", file)
        val adapter = BackupDocuments(context.contentResolver)
        val password = "public-document-test-password".toCharArray()
        val encrypted = VaultDocument().use { BackupService.export(it, password) }
        try {
            adapter.write(uri, encrypted)
            assertArrayEquals(encrypted, file.readBytes())
            val read = adapter.read(uri)
            try { BackupService.decrypt(read, password).use { assertTrue(it.entries.isEmpty()) } }
            finally { read.fill(0) }
        } finally { password.fill('\u0000'); encrypted.fill(0); file.delete() }
    }

    @Test fun oversizedContentUriIsRejectedWithoutModifyingSource() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = context.cacheDir.resolve("test-document-fixtures").apply { mkdirs() }
        val file = directory.resolve("${UUID.randomUUID()}.xallor")
        val length = Envelope.MAX_PLAINTEXT.toLong() + 1024
        RandomAccessFile(file, "rw").use { it.setLength(length) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.test-fixtures", file)
        try {
            try { BackupDocuments(context.contentResolver).read(uri); fail("Oversized file was accepted") }
            catch (_: IOException) { /* Expected bounded read failure. */ }
            assertEquals(length, file.length())
        } finally { file.delete() }
    }
}
