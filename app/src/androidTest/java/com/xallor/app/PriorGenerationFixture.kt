package com.xallor.app

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.*
import com.xallor.sync.*
import com.xallor.vault.VaultDocument
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Real production transaction/wrapper fixture; no disk-state or Keystore mock. */
internal object PriorGenerationFixture {
    fun create(context:Context,activity:MainActivity):File {
        val key=com.xallor.crypto.Envelope.randomKey()
        try {
            VaultDocument(listOf(TokenEntry("Prior Fixture","prior-selected",SecretBytes(ByteArray(20) {7})))).use {document ->
                VaultReplacement.prepare(VaultLocations(context.noBackupFilesDir.toPath()),document,key).use {replacement ->
                    val wrapper=DeviceVaultKey(context,replacement.directory.toFile())
                    fun invoke(operation:((Result<ByteArray>)->Unit)->Unit):ByteArray {
                        val future=CompletableFuture<ByteArray>()
                        InstrumentationRegistry.getInstrumentation().runOnMainSync {operation {it.fold(future::complete,future::completeExceptionally)}}
                        return future.get(10,TimeUnit.SECONDS)
                    }
                    invoke {wrapper.protectReplacement(activity,key,false,it)}.fill(0)
                    val opened=invoke {wrapper.open(activity,false,it)}
                    try {assertArrayEquals(key,opened)} finally {opened.fill(0)}
                    replacement.commit(key,{wrapper.verifyUnchangedEnvelope()})
                    assertTrue(replacement.committed)
                    val directory=replacement.directory.toFile()
                    record(context,directory)
                    return directory
                }
            }
        } finally {key.fill(0)}
    }
    fun record(context:Context,directory:File) {
        context.testEvidenceDirectory().resolve("prior-generation.json").writeText(JSONObject()
            .put("directory",directory.name).put("files",JSONObject(RecoveryAccountChecks.oldSnapshot(directory))).toString())
    }
}
