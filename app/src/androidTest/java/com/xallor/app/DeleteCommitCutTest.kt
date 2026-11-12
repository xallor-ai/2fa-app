package com.xallor.app

import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.sync.LocalVaultRepository
import com.xallor.sync.SyncJournalStore
import com.xallor.vault.EncryptedFileStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal fun deletionCut():String=InstrumentationRegistry.getArguments().getString("deletionCut").also {check(it in setOf("before","after"))}!!

/** Controlled real storage boundaries; this test MUST be externally interrupted, never credited as OK. */
@RunWith(AndroidJUnit4::class)
class DeleteCommitCutTest : LockedUndoUi() {
    companion object { @JvmStatic @BeforeClass fun fixture()=LockedUndoFlowTest.fixture() }
    private val held=AtomicBoolean(false)
    private val heldSince=AtomicLong(0)
    private val checkpoint=AtomicReference<JSONObject?>(null)
    private val stopObserver=AtomicBoolean(false)
    private fun waitPlain(timeout:Long,test:()->Boolean) {
        val end=SystemClock.elapsedRealtime()+timeout
        while(!test()) {check(SystemClock.elapsedRealtime()<end) {"Deletion cut boundary timed out"};Thread.sleep(10)}
    }
    private fun holdUiForDeletionCut(release:CountDownLatch,proof:JSONObject) {
        check(Looper.myLooper()==Looper.getMainLooper())
        heldSince.set(SystemClock.elapsedRealtime());held.set(true)
        checkpoint.set(proof.put("heldSince",heldSince.get()).put("holdDeadline",heldSince.get()+12000))
        try {check(release.await(12000,TimeUnit.MILLISECONDS)) {"Host did not kill held Main"}}
        finally {held.set(false)}
        error("Host unexpectedly released held Main")
    }
    @Test fun externalKillAtStagedOrCommittedDeletion() {
        val cut=deletionCut();val home=context.noBackupFilesDir
        val release=CountDownLatch(1);var holder:Thread?=null;var observer:Thread?=null
        try {
            val (id,survivor)=seedProtectedWindowPair()
            val db=rule.runOnIdle {LocalVaultRepository::class.java.cast(VaultViewModel::class.java.getDeclaredField("store").apply {isAccessible=true}.get(model))!!}
            val baselineRevision=rule.runOnIdle {db.readLocalWithRevision().let {(r,d)->d.close();r}}
            val baseline=DeletionCutFiles.snapshot(home);val wrapper=DeletionCutFiles.digest(home.resolve("key-envelope.json"))
            rule.onNodeWithText("GitHub").performClick();rule.onNodeWithText("删除账号").performScrollTo().assertIsEnabled()
            val prefix="delete-cut-$cut-"
            val ready=JSONObject().put("cut",cut).put("pid",Process.myPid()).put("uid",Process.myUid())
                .put("id",id).put("survivorId",survivor).put("baselineRevision",baselineRevision)
                .put("files",DeletionCutFiles.json(baseline)).put("keyEnvelopeSha",wrapper)
            DeletionCutFiles.write(evidence.resolve(prefix+"ready.json"),ready)
            waitPlain(30000) {evidence.resolve(prefix+"challenge.txt").isFile}
            val challenge=evidence.resolve(prefix+"challenge.txt").readText().trim()
            check(challenge.matches(Regex("[a-f0-9-]{36}")))
            val main=Looper.getMainLooper().thread
            observer=Thread({
                try {
                    waitPlain(30000) {stopObserver.get() || checkpoint.get()!=null}
                    if(stopObserver.get()) return@Thread
                    val proof=JSONObject(checkpoint.get()!!.toString())
                    val stacks=Thread.getAllStackTraces()
                    val frames=if(cut=="before") stacks.entries.firstOrNull {(thread,stack)->
                        thread.state==Thread.State.BLOCKED && stack.any {it.className=="com.xallor.vault.EncryptedFileStore" && it.methodName=="replaceAtomically"} &&
                            stack.any {it.className=="com.xallor.sync.SyncJournalStore" && it.methodName=="updateLocal"}
                    }?.value?.toList() else stacks[main]?.toList()
                    check(held.get() && SystemClock.elapsedRealtime()<proof.getLong("holdDeadline"))
                    check(frames!=null)
                    if(cut=="after") check(frames.any {it.className=="com.xallor.app.DeleteCommitCutTest" && it.methodName=="holdUiForDeletionCut"})
                    check(model.state.value.busy && !model.state.value.locked && model.state.value.tokens.any {it.id==id})
                    val now=DeletionCutFiles.snapshot(home)
                    check(now==DeletionCutFiles.decode(proof.getJSONObject("files")))
                    proof.put("passed",true).put("proofVersion",1).put("cut",cut).put("challenge",challenge)
                        .put("pid",Process.myPid()).put("uid",Process.myUid()).put("observedAt",SystemClock.elapsedRealtime())
                        .put("heldActive",held.get()).put("uiStillOld",true)
                        .put("frames",JSONArray(frames.filter {it.className.startsWith("com.xallor.")}.map {it.className+"."+it.methodName}))
                    DeletionCutFiles.write(evidence.resolve(prefix+"witness.json"),proof)
                } catch(error:Throwable) {
                    DeletionCutFiles.write(evidence.resolve(prefix+"witness.json"),JSONObject().put("passed",false).put("errorType",error.javaClass.simpleName)
                        .put("errorFrame",error.stackTrace.firstOrNull()?.toString()).put("heldActive",held.get())
                        .put("observedAt",SystemClock.elapsedRealtime()).put("challenge",challenge))
                }
            },"delete-cut-observer").apply {isDaemon=true;start()}
            val proof=JSONObject().put("id",id).put("survivorId",survivor).put("baselineRevision",baselineRevision).put("keyEnvelopeSha",wrapper)
            if(cut=="before") {
                val storage=LocalVaultRepository::class.java.getDeclaredField("storage").apply {isAccessible=true}.get(db) as SyncJournalStore
                val manifest=SyncJournalStore::class.java.getDeclaredField("manifest").apply {isAccessible=true}.get(storage) as EncryptedFileStore
                val path=EncryptedFileStore::class.java.getDeclaredField("file").apply {isAccessible=true}.get(manifest) as java.nio.file.Path
                check(java.nio.file.Files.isSameFile(path,home.resolve("vault-state/state.bin").toPath()))
                val gate=EncryptedFileStore::class.java.getDeclaredField("commitGate").apply {isAccessible=true}.get(manifest)!!
                holder=Thread({synchronized(gate) {
                    heldSince.set(SystemClock.elapsedRealtime());held.set(true)
                    try {release.await(30000,TimeUnit.MILLISECONDS)} finally {held.set(false)}
                }},"delete-commit-monitor-holder").apply {isDaemon=true;start()}
                waitPlain(5000) {held.get()}
                rule.onNodeWithText("删除账号").performClick()
                waitPlain(10000) {Thread.getAllStackTraces().any {(thread,frames)->thread.state==Thread.State.BLOCKED && frames.any {it.className=="com.xallor.vault.EncryptedFileStore" && it.methodName=="replaceAtomically"}}}
                val staged=DeletionCutFiles.snapshot(home)
                check(staged.getValue("state.bin")==baseline.getValue("state.bin"))
                val added=staged.keys-baseline.keys
                val objects=added.filter {it.startsWith("objects/")}
                val temps=added.filter {it.startsWith(".state.bin-") && it.endsWith(".tmp")}
                check(objects.isNotEmpty() && temps.size==1)
                proof.put("files",DeletionCutFiles.json(staged)).put("newObjects",JSONArray(objects)).put("temporary",temps.single())
                    .put("heldSince",heldSince.get()).put("holdDeadline",heldSince.get()+30000).put("monitorOnActualManifest",true)
                checkpoint.set(proof)
                waitPlain(30000) {false}
            } else {
                val action=rule.onNodeWithText("删除账号").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                rule.runOnIdle {
                    val started=SystemClock.elapsedRealtime();assertTrue(action())
                    // Observe only the atomically replaced index while the writer may
                    // still collect/create objects. Inventory is read after journal synchronization.
                    waitPlain(3000) {DeletionCutFiles.digest(home.resolve("vault-state/state.bin"))!=baseline.getValue("state.bin").sha256}
                    db.readLocalWithRevision().let {(revision,doc)->doc.use {
                        assertEquals(baselineRevision+1,revision);assertEquals(survivor,it.entries.single().id)
                        val pending=checkNotNull(it.pendingUndo);assertEquals(id,pending.token.id)
                        proof.put("revisionAtCommit",revision).put("operation",pending.operationId).put("undoStarted",pending.startedElapsedMillis)
                        assertEquals(pending.operationId,it.deletions.single().operationId)
                    }}
                    check(model.state.value.tokens.any {it.id==id})
                    val committed=DeletionCutFiles.snapshot(home)
                    check(committed.keys.none {it.startsWith(".state.bin-")})
                    proof.put("mainStarted",started).put("committedAt",SystemClock.elapsedRealtime()).put("files",DeletionCutFiles.json(committed))
                        .put("newObjects",JSONArray((committed.keys-baseline.keys).filter {it.startsWith("objects/")}))
                    holdUiForDeletionCut(release,proof)
                }
            }
            error("External kill did not interrupt the test")
        } finally {
            stopObserver.set(true);release.countDown();holder?.join(1000);observer?.join(1000)
        }
    }
}
