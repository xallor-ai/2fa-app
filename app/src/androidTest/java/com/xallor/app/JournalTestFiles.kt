package com.xallor.app

import android.content.Context
import com.xallor.sync.SyncJournalStore
import com.xallor.vault.VaultDocument
import java.nio.file.Files
import java.util.Comparator

internal object JournalTestFiles {
    fun read(context: Context, key: ByteArray): VaultDocument =
        SyncJournalStore(context.noBackupFilesDir.resolve("vault-state").toPath(), key).use { it.readLocal() }
    fun ciphertext(context: Context): String = context.noBackupFilesDir.resolve("vault-state").walkTopDown()
        .filter { it.isFile }.joinToString("") { it.readBytes().toString(Charsets.ISO_8859_1) }
    fun resetDedicatedDebug(context: Context) {
        check(context.packageName == "com.xallor.app.debug")
        val parent = context.noBackupFilesDir.toPath().toAbsolutePath().normalize()
        val target = parent.resolve("vault-state").normalize()
        check(target.parent == parent)
        if (Files.exists(target)) Files.walk(target).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach {
            check(it.toAbsolutePath().normalize().startsWith(target)); Files.delete(it)
        } }
    }
}
