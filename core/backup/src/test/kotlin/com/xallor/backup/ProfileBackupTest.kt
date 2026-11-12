package com.xallor.backup

import com.xallor.model.*
import com.xallor.vault.*
import com.xallor.importer.OtpUri
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ProfileBackupTest {
    private fun id(n:Int)=UUID(0,n.toLong()).toString()
    private fun doc(seed:Int)=VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){seed.toByte()}),id=id(1),accountAlias="alias")))
    @Test fun `encrypted backup carries profile remapped with colliding selected token id`() {
        doc(7).use { incoming -> ProfileMetadata.put(incoming,id(1),ProviderProfile("github","api.github.com","123","latest","GitHub","original",1)).use {source ->
            val uri=OtpUri.export(source.entries.single());val encrypted=BackupService.export(source,"public backup password".toCharArray())
            BackupService.decrypt(encrypted,"public backup password".toCharArray()).use { decrypted ->
                doc(8).use { current -> BackupService.preview(current,decrypted,setOf(id(1))).use { preview ->
                    assertEquals(1,preview.added);val added=preview.document.entries.single {it.id!=id(1)}
                    assertEquals(uri,OtpUri.export(added));assertEquals("latest",ProfileMetadata.read(preview.document,added)!!.login)
                    assertEquals("alias",ProfileMetadata.display(preview.document,added));assertNull(ProfileMetadata.read(preview.document,preview.document.entries.single {it.id==id(1)}))
                } }
                doc(8).use {current->BackupService.preview(current,decrypted,emptySet()).use {assertTrue(it.document.extensions.isEmpty())}}
            }
        } }
    }
    @Test fun `deleted undo metadata is absent from portable backup`() {
        doc(7).use {d->ProfileMetadata.put(d,id(1),ProviderProfile("github","api.github.com","123","latest","GitHub","original",1)).use {source->
            DeletionHistory.delete(source,id(1),VaultTime(1,1,"boot")).use {deleted->
                val raw=BackupService.export(deleted,"public backup password".toCharArray())
                BackupService.decrypt(raw,"public backup password".toCharArray()).use {assertTrue(it.entries.isEmpty());assertTrue(it.extensions.isEmpty())}
            }
        } }
    }
}
