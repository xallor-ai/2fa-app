package com.xallor.app

import android.content.Context
import com.xallor.account.*
import com.xallor.client.*
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

internal object CloudCutAssertions {
    private fun vault(document:VaultDocument) {
        val token=document.entries.single()
        assertEquals(UUID(0,1).toString(),token.id);assertEquals("GitHub",token.issuer)
        assertEquals("cloud-original",token.accountLabel);assertEquals("cloud-alias",token.accountAlias)
        assertEquals(UUID(0,2).toString(),token.groupId);assertEquals("github",token.iconId)
        assertEquals(OtpParameters(OtpAlgorithm.SHA512,8,45),token.parameters)
        token.secret.useBytes {assertArrayEquals(ByteArray(20) {9},it)}
        assertEquals(UUID(0,2).toString(),document.groups.single().id);assertEquals("Cloud Group",document.groups.single().name)
        assertTrue(document.deletions.isEmpty());assertNull(document.pendingUndo);assertTrue(document.extensions.isEmpty())
    }
    private fun document(value:SyncDocument) {vault(value.vault);assertEquals(setOf(UUID(0,3).toString()),value.deletedGroups)}

    fun inspect(context:Context,directory:File,key:ByteArray,head:SyncHead,enabled:Boolean,fixture:JSONObject,method:String) {
        check(method in setOf("password","email-recovery-key"))
        val before=RecoveryAccountChecks.oldSnapshot(directory)
        LocalVaultRepository(directory.toPath(),key).use {repository ->
            repository.initialize();repository.readLocal().use(::vault)
            val status=repository.journal.status()
            assertEquals(head.scope,status.scope);assertEquals(head.version,status.baseline);assertEquals(head.version,status.observed)
            assertEquals(enabled,status.enabled);assertNull(status.pendingOperation);assertNull(status.reviewId);assertNull(status.resetTarget)
            if(enabled) repository.journal.readBase(repository.journal.acquire()).use(::document)
        }
        if(!enabled) {
            // Only a private ciphertext COPY is enabled to obtain a read lease.
            // The actual disabled journal/account remain untouched and checked.
            val temporary=context.cacheDir.resolve("cloud-baseline-${UUID.randomUUID()}")
            check(!temporary.exists() && temporary.mkdir())
            try {
                val source=directory.resolve("vault-state")
                source.walkTopDown().forEach {file ->
                    check(!Files.isSymbolicLink(file.toPath()))
                    val target=temporary.resolve("vault-state").resolve(file.relativeTo(source).path)
                    if(file.isDirectory) check(target.isDirectory || target.mkdirs()) else file.copyTo(target,false)
                }
                fun fingerprints(root:File)=root.walkTopDown().filter {it.isFile}.associate {file ->file.relativeTo(root).invariantSeparatorsPath to
                    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}}
                assertEquals(fingerprints(source),fingerprints(temporary.resolve("vault-state")))
                LocalVaultRepository(temporary.toPath(),key).use {copy ->
                    copy.initialize();assertFalse(copy.journal.status().enabled)
                    copy.journal.setEnabled(true);copy.journal.readBase(copy.journal.acquire()).use(::document)
                }
            } finally {
                check(temporary.canonicalFile.parentFile==context.cacheDir.canonicalFile)
                check(temporary.deleteRecursively());check(!temporary.exists())
            }
        }
        EncryptedFileStore(directory.toPath().resolve("account.bin"),key,"xallor:account-local:v1").use {store ->store.inspect {raw ->
            AccountLocalCodec.decode(checkNotNull(raw)).use {account ->
                val session=checkNotNull(account.session);val bundle=checkNotNull(account.bundle);val root=checkNotNull(account.root)
                assertEquals(head.scope,session.account.scope);assertEquals(head.scope,bundle.scope);assertEquals(head.scope,root.scope)
                assertEquals(fixture.getString("email"),session.account.email);assertEquals(enabled,account.syncEnabled)
                assertEquals(method=="email-recovery-key",account.recovery!=null)
                account.recovery?.export()?.let {saved ->
                    val expected=fixture.getString("recovery").toCharArray()
                    try {assertArrayEquals(expected,saved)} finally {saved.fill('\u0000');expected.fill('\u0000')}
                }
                // Persisted session and root must work against the actual server.
                // Use the direct fixture port so this explicit read is not an
                // application automatic-sync event in the proxy audit.
                AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getInt("port")}")).use {api ->
                    val snapshot=api.syncSnapshot(session.accessToken,head.scope).execute();assertEquals(head,snapshot.head)
                    SyncEncryption.open(snapshot,root).use(::document)
                    account.recovery?.unlock(bundle)?.use {storedRecoveryRoot ->
                        SyncEncryption.open(snapshot,storedRecoveryRoot).use(::document)
                    }
                    val password=fixture.getString("password").toCharArray()
                    try {AccountKeys.derivePassword(bundle.scope,bundle.password,password).use {derived ->derived.unlock(bundle).use {unwrapped ->
                        SyncEncryption.open(snapshot,unwrapped).use(::document)
                    }}} finally {password.fill('\u0000')}
                    val recovery=fixture.getString("recovery").toCharArray()
                    try {RecoveryKey.parse(recovery).use {it.unlock(bundle).use {unwrapped ->
                        SyncEncryption.open(snapshot,unwrapped).use(::document)
                    }}} finally {recovery.fill('\u0000')}
                }
            }
        }}
        assertEquals(before,RecoveryAccountChecks.oldSnapshot(directory))
    }
}
