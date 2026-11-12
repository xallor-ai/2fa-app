package com.xallor.app.account

import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.util.UUID

class ReviewUiTest {
    @TempDir lateinit var temporary: Path
    private fun id(n: Int)=UUID(0,n.toLong()).toString()
    private val scope=AccountScope(id(100),id(101))
    private val head=SyncHead(scope,SyncVersion(id(102),1,1),true)
    private val clock=VaultTime(1000,1000,"test")
    private fun token(n: Int=1,alias: String="base",seed: Int=1)=TokenEntry("GitHub","original",SecretBytes(ByteArray(20){seed.toByte()}),id=id(n),accountAlias=alias)
    private fun review(base: VaultDocument,local: VaultDocument,remote: VaultDocument,verify: (SyncJournalStore,SyncLease)->Unit) {
        base.use { local.use { remote.use {
            SyncJournalStore(Files.createTempDirectory(temporary,"review"),ByteArray(32){7}).use { db ->
                db.initialize(base); db.bind(scope); val lease=db.acquire(); db.observe(lease,head)
                SyncDocument(base.copyOwned()).use { db.acceptDownload(lease,db.status().localRevision,head,it,clock) }
                db.updateLocal { local.copyOwned() }; val next=head.copy(version=head.version.copy(revision=2));db.observe(lease,next)
                SyncDocument(remote.copyOwned()).use { db.holdReview(lease,db.status().localRevision,next,it,clock) }
                verify(db,lease)
            }
        } } }
    }
    @Test fun tokenPreviewOwnsNoSecretsAndTracksSavedChoice() = review(VaultDocument(listOf(token())),
        VaultDocument(listOf(token(alias="local",seed=2))),VaultDocument(listOf(token(alias="remote",seed=3)))) { db,lease ->
        val ui=db.readReview(lease)!!.use(::reviewUi)
        assertTrue(ui.fields.single().secretChanged);assertTrue(ui.fields.single().allowsBoth)
        assertTrue(ui.fields.single().local.contains("名称：local")); assertTrue(ui.fields.single().remote.contains("名称：remote"))
        assertFalse(ui.ready); assertEquals("ReviewUi([REDACTED])",ui.toString())
        db.saveReview(lease,ui.id,ui.revision,mapOf(ui.fields.single().key to MergeChoice.BOTH))
        val selected=db.readReview(lease)!!.use(::reviewUi)
        assertEquals(MergeChoice.BOTH,selected.fields.single().selected); assertTrue(selected.ready)
        assertTrue(selected.revision>ui.revision); assertFalse(db.readReview(lease)!!.use { it.approved })
        assertNull(db.pending(lease))
    }
    @Test fun groupAndOpaqueExtensionPreviewDistinguishSidesAndBoundText() = review(
        VaultDocument(groups=listOf(TokenGroup(id(5),"Base")),extensions=JsonObject(mapOf("feature" to JsonPrimitive("base")))),
        VaultDocument(groups=listOf(TokenGroup(id(5),"Local")),extensions=JsonObject(mapOf("feature" to JsonPrimitive("a".repeat(3000))))),
        VaultDocument(groups=listOf(TokenGroup(id(5),"Remote")),extensions=JsonObject(mapOf("feature" to JsonPrimitive("remote"))))) { db,lease ->
        val ui=db.readReview(lease)!!.use(::reviewUi)
        assertEquals(2,ui.fields.size)
        val group=ui.fields.first { it.key.kind==MergeKind.GROUP };assertTrue(group.local.contains("Local"));assertTrue(group.remote.contains("Remote"))
        val extra=ui.fields.first { it.key.kind==MergeKind.EXTENSION };assertFalse(extra.allowsBoth);assertTrue(extra.local.length<2100);assertTrue(extra.local.contains("截断"))
    }
    @Test fun duplicateCandidatesAndExplicitKeepAllAreDistinctFromNoSelection() = review(VaultDocument(),
        VaultDocument(listOf(token(1,"local"))),VaultDocument(listOf(token(2,"remote")))) { db,lease ->
        val ui=db.readReview(lease)!!.use(::reviewUi)
        assertTrue(ui.fields.isEmpty());assertFalse(ui.ready);assertNull(ui.duplicates.single().selected)
        assertEquals(setOf(id(1),id(2)),ui.duplicates.single().candidates.map { it.first }.toSet())
        db.saveReview(lease,ui.id,ui.revision,emptyMap(),mapOf(ui.duplicates.single().key to CollisionChoice()))
        val saved=db.readReview(lease)!!.use(::reviewUi)
        assertTrue(saved.ready); assertNotNull(saved.duplicates.single().selected);assertNull(saved.duplicates.single().selected!!.keepId)
    }
}
