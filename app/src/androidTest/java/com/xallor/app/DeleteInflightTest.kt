package com.xallor.app

import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.VaultDocument
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

private fun deletionCase():String = InstrumentationRegistry.getArguments().getString("deletionCase").also {
    check(it in setOf("before-lock","after-lock"))
}!!

private fun sha(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}

@RunWith(AndroidJUnit4::class)
class DeleteInflightFlowTest : LockedUndoUi() {
    companion object { @JvmStatic @BeforeClass fun fixture()=LockedUndoFlowTest.fixture() }
    private fun repository()=VaultViewModel::class.java.getDeclaredField("store").apply {isAccessible=true}.get(model) as LocalVaultRepository
    private fun generation()=VaultViewModel::class.java.getDeclaredField("generation").apply {isAccessible=true}.getLong(model)
    private fun jobs()=model.viewModelScope.coroutineContext[Job]!!.children.toSet()
    private fun waitPlain(timeout:Long,condition:()->Boolean) {
        val deadline=SystemClock.elapsedRealtime()+timeout
        while(!condition()) {check(SystemClock.elapsedRealtime()<deadline) {"Deletion boundary wait timed out"};Thread.sleep(20)}
    }
    private fun marker(stage:String,data:JSONObject=JSONObject()) {
        val p=evidence.resolve("delete-${deletionCase()}-$stage.json").toPath()
        val temporary=p.resolveSibling(p.fileName.toString()+".tmp")
        data.put("case",deletionCase()).put("stage",stage).put("pid",Process.myPid()).put("uid",Process.myUid()).put("at",SystemClock.elapsedRealtime())
        temporary.toFile().writeText(data.toString(2));Files.move(temporary,p,ATOMIC_MOVE)
    }

    @Test fun lockAtRealJournalBoundaryAndRejectLatePublication() {
        val case=deletionCase();val report=JSONObject().put("passed",false).put("case",case).put("phase","seed").put("proofVersion",1)
        var captured:Set<Job> = emptySet()
        try {
            val (id,survivor)=seedProtectedWindowPair()
            val db=rule.runOnIdle {repository()}
            val baseline=rule.runOnIdle {db.readLocalWithRevision().let {(revision,doc)->doc.close();revision}}
            val cipher=context.noBackupFilesDir.resolve("vault-state/state.bin")
            val before=sha(cipher)
            val host=rule.activity
            rule.onNodeWithText("GitHub").performClick();rule.onNodeWithText("删除账号").performScrollTo()
            val baselineJobs=rule.runOnIdle {jobs()}
            val oldGeneration=rule.runOnIdle {generation()}
            marker("ready",JSONObject().put("home",context.noBackupFilesDir.absolutePath).put("evidence",evidence.absolutePath)
                .put("baselineRevision",baseline).put("beforeCipher",before))
            report.put("baselineRevision",baseline).put("beforeCipher",before).put("generationBefore",oldGeneration)
            var operation="";var undoStarted=0L
            if(case=="before-lock") {
                waitPlain(30000) {evidence.resolve("delete-before-lock-held.json").isFile}
                val held=JSONObject(evidence.resolve("delete-before-lock-held.json").readText())
                assertNotEquals(Process.myPid(),held.getInt("pid"));assertEquals(Process.myUid(),held.getInt("uid"))
                assertEquals("vault-state/state.bin.lock",held.getString("lockRelative"))
                rule.onNodeWithText("删除账号").performClick()
                captured=rule.runOnIdle {jobs()-baselineJobs};assertTrue(captured.isNotEmpty())
                var frames:List<StackTraceElement>?=null
                waitPlain(10000) {
                    frames=Thread.getAllStackTraces().values.map {it.toList()}.firstOrNull {stack->
                        stack.any {it.className=="com.xallor.sync.SyncJournalStore" && it.methodName=="updateLocal"} &&
                        stack.any {it.className=="com.xallor.vault.EncryptedFileStore" && it.methodName=="withFileLock"} &&
                        stack.any {it.className.endsWith("FileChannelImpl") && it.methodName=="lock"}
                    };frames!=null
                }
                report.put("blockedAt",SystemClock.elapsedRealtime()).put("stack",JSONArray(frames!!.filter {
                    it.className.startsWith("com.xallor.") || it.className.endsWith("FileChannelImpl")
                }.map {it.className+"."+it.methodName}))
                assertEquals(before,sha(cipher))
                report.put("phase","home-lock");device.pressHome()
                rule.waitUntil(10000) {model.state.value.locked}
                report.put("lockedAt",SystemClock.elapsedRealtime())
                inspect {assertNull(it)}
                rule.runOnIdle {assertTrue(model.state.value.tokens.isEmpty());assertNull(model.state.value.undoOperation)}
                assertEquals(before,sha(cipher))
                marker("locked",JSONObject().put("beforeCipher",before).put("generationAfter",rule.runOnIdle {generation()}))
                waitPlain(30000) {evidence.resolve("delete-before-lock-gate-exited.json").isFile}
                report.put("gateExitedObservedAt",SystemClock.elapsedRealtime())
            } else {
                waitPlain(30000) {evidence.resolve("delete-after-lock-start.txt").isFile}
                val action=rule.onNodeWithText("删除账号").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
                report.put("phase","controlled-main-ordering")
                rule.runOnIdle {
                    assertSame(Looper.getMainLooper(),Looper.myLooper())
                    report.put("mainStarted",SystemClock.elapsedRealtime())
                    assertTrue(action())
                    captured=jobs()-baselineJobs;assertTrue(captured.isNotEmpty())
                    val deadline=SystemClock.elapsedRealtime()+3000
                    while(sha(cipher)==before) {check(SystemClock.elapsedRealtime()<deadline) {"No commit observed inside bounded main ordering"};Thread.sleep(10)}
                    report.put("committedObservedAt",SystemClock.elapsedRealtime())
                    db.readLocalWithRevision().let {(revision,doc)->doc.use {
                        assertEquals(baseline+1,revision)
                        assertEquals(survivor,it.entries.single().id)
                        val pending=checkNotNull(it.pendingUndo);assertEquals(id,pending.token.id)
                        operation=pending.operationId;undoStarted=pending.startedElapsedMillis
                        assertEquals(operation,it.deletions.single().operationId)
                    }}
                    // The real encrypted journal is newer while Main is still inside this
                    // one runnable. Its UI continuation cannot have run in between.
                    assertTrue(captured.any {!it.isCompleted})
                    assertTrue(model.state.value.tokens.any {it.id==id})
                    val doc=VaultViewModel::class.java.getDeclaredField("document").apply {isAccessible=true}.get(model) as VaultDocument
                    assertNull(doc.pendingUndo);assertTrue(doc.entries.any {it.id==id})
                    report.put("readCommittedAt",SystemClock.elapsedRealtime()).put("uiStillOldAtCommit",true)
                        .put("localRevisionAtCommit",baseline+1).put("committedCipher",sha(cipher))
                    MainActivity::class.java.getDeclaredMethod("lockInterface").apply {isAccessible=true}.invoke(host)
                    report.put("lockedAt",SystemClock.elapsedRealtime())
                    assertTrue(model.state.value.locked);assertTrue(model.state.value.tokens.isEmpty())
                    report.put("mainFinishedAt",SystemClock.elapsedRealtime())
                    assertTrue("Controlled Main ordering exceeded its complete observation budget",report.getLong("mainFinishedAt")-report.getLong("mainStarted")<=4000)
                }
            }
            waitPlain(15000) {captured.all {it.isCompleted}}
            report.put("mutationJobsCompletedAt",SystemClock.elapsedRealtime()).put("capturedJobs",captured.size)
            rule.runOnIdle {
                assertTrue(model.state.value.locked);assertTrue(model.state.value.tokens.isEmpty());assertTrue(model.state.value.groups.isEmpty())
                assertNull(model.state.value.undoOperation);assertNull(model.state.value.error)
                assertThrows(IllegalStateException::class.java) {db.readLocal().close()}
                report.put("generationAfter",generation());assertTrue(generation()>oldGeneration)
            }
            inspect {assertNull(it)}
            if(case=="before-lock") assertEquals(before,sha(cipher))
            else {
                // A real Home/return follows the controlled commit-versus-lock ordering.
                device.pressHome()
                SystemClock.sleep((undoStarted+10100-SystemClock.elapsedRealtime()).coerceAtLeast(0))
            }
            report.put("phase","unlock");launch();pin()
            if(case=="before-lock") {
                assertOriginalProtectedPair(id,survivor)
                assertEquals(baseline,rule.runOnIdle {repository().journal.status().localRevision})
                assertEquals(before,sha(cipher))
            } else assertFinalDeletion(id,operation,survivor)
            report.put("finalCipher",sha(cipher)).put("postUnlockOutcome",if(case=="before-lock") "original" else "deleted")
            evidence.resolve("delete-inflight-state.json").writeText(JSONObject().put("case",case).put("id",id).put("survivorId",survivor)
                .put("operation",operation).put("pid",Process.myPid()).toString(2))
            report.put("passed",true).put("phase","complete").put("systemPins",pins).put("operation",operation).put("undoStarted",undoStarted)
        } finally {
            report.put("contentsRecorded",false)
            marker("result",report)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class DeleteInflightResumeTest : LockedUndoUi() {
    @Test fun newProtectedProcessKeepsObservedCommitOutcome() {
        val state=JSONObject(evidence.resolve("delete-inflight-state.json").readText())
        assertEquals(deletionCase(),state.getString("case"));assertNotEquals(state.getInt("pid"),Process.myPid())
        pin()
        if(deletionCase()=="before-lock") assertOriginalProtectedPair(state.getString("id"),state.getString("survivorId"))
        else assertFinalDeletion(state.getString("id"),state.getString("operation"),state.getString("survivorId"))
        evidence.resolve("delete-${deletionCase()}-resume.json").writeText(JSONObject().put("passed",true).put("case",deletionCase())
            .put("previousPid",state.getInt("pid")).put("pid",Process.myPid()).put("systemPins",pins).put("contentsRecorded",false).toString(2))
    }
}
