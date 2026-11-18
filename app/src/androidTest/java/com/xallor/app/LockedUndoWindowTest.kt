package com.xallor.app

import android.app.KeyguardManager
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xallor.model.OtpAlgorithm
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Real UI/PIN and original production clock; no extended undo duration or business retry. */
@RunWith(AndroidJUnit4::class)
class LockedUndoWindowFlowTest : LockedUndoUi() {
    companion object { @JvmStatic @BeforeClass fun fixture() = LockedUndoFlowTest.fixture() }

    private fun delete(id: String): Pair<String,Long> {
        rule.onNodeWithText("GitHub").performClick(); rule.onNodeWithText("删除账号").performScrollTo().performClick(); visible("撤销")
        return inspect {
            val pending = checkNotNull(it?.pendingUndo)
            assertEquals(id,pending.token.id)
            pending.operationId to pending.startedElapsedMillis
        }
    }
    private fun returnWithinWindow(id: String, operation: String, started: Long, report: JSONObject, suffix: String) {
        device.pressHome()
        rule.waitUntil(5000) { model.state.value.locked }
        report.put("locked"+suffix,SystemClock.elapsedRealtime())
        inspect { assertNull(it) }
        assertTrue("Lock must occur before the original deadline",SystemClock.elapsedRealtime()<started+10000)
        launch(); pin()
        assertTrue("PIN return exceeded the original window; never extend it to pass",SystemClock.elapsedRealtime()<started+10000)
        rule.waitUntil((started+10000-SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
            !model.state.value.locked && !model.state.value.busy &&
                rule.onAllNodesWithText("撤销").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
        }
        inspect {
            val doc = checkNotNull(it); val pending=checkNotNull(doc.pendingUndo)
            assertEquals(operation,pending.operationId);assertEquals(started,pending.startedElapsedMillis)
            assertEquals(id,pending.token.id);assertEquals("Notion",doc.entries.single().issuer)
        }
        assertEquals(operation,model.state.value.undoOperation)
        report.put("returned"+suffix,SystemClock.elapsedRealtime())
        assertTrue("Undo must still be within its original window",SystemClock.elapsedRealtime()<started+10000)
    }

    @Test fun realPinReturnCanUndoButCannotRestartOriginalWindow() {
        val report=JSONObject().put("passed",false).put("phase","create").put("windowProofVersion",2).put("contentsRecorded",false)
            .put("guardBoundary","live-app-entry").put("detachedReplayUsed",false)
        try {
            val (id,survivor)=seedProtectedWindowPair()
            report.put("phase","return-and-undo")
            val (operationA,startedA)=delete(id);report.put("startedA",startedA)
            returnWithinWindow(id,operationA,startedA,report,"A")
            // A normal installed UI click, bracketed conservatively by real elapsed time.
            report.put("clickBefore",SystemClock.elapsedRealtime())
            rule.onNodeWithText("撤销").performClick()
            report.put("clickAfter",SystemClock.elapsedRealtime())
            assertTrue("Actual UI undo click crossed the original deadline",report.getLong("clickAfter")<startedA+10000)
            assertOriginalProtectedPair(id,survivor)
            report.put("liveUndoPositive",true)
            report.put("restoredAt",SystemClock.elapsedRealtime())

            report.put("phase","return-without-undo")
            val (operationB,startedB)=delete(id);report.put("startedB",startedB)
            assertNotEquals(operationA,operationB);assertTrue(startedB>startedA)
            returnWithinWindow(id,operationB,startedB,report,"B")
            SystemClock.sleep((startedB+10100-SystemClock.elapsedRealtime()).coerceAtLeast(0))
            // Observe natural UI expiry BEFORE the controlled expired calls can update state.
            rule.waitUntil(2000) { rule.onAllNodesWithText("撤销").fetchSemanticsNodes().isEmpty() }
            report.put("undoGoneB",SystemClock.elapsedRealtime())
            // Observe production cleanup before any expired call could trigger it.
            assertFinalDeletion(id,operationB,survivor)
            report.put("naturalFinalB",SystemClock.elapsedRealtime())
            assertTrue("Natural snapshot cleanup exceeded its observation budget",report.getLong("naturalFinalB")<=startedB+12500)
            report.put("naturalExpiryObserved",true)
            var expiredNoopCompleted=false
            rule.runOnIdle {
                report.put("expiredCallBefore",SystemClock.elapsedRealtime())
                assertTrue(report.getLong("expiredCallBefore")>=startedB+10000)
                assertFalse(model.state.value.busy);assertFalse(model.state.value.locked)
                model.undo(operationB) {expiredNoopCompleted=true}
                report.put("expiredCallAfter",SystemClock.elapsedRealtime())
            }
            assertFinalDeletion(id,operationB,survivor) {expiredNoopCompleted}
            assertNull(model.state.value.error);report.put("expiredNoopCompleted",expiredNoopCompleted)
            report.put("finalObserved",SystemClock.elapsedRealtime())
            evidence.resolve("locked-undo-window-state.json").writeText(JSONObject().put("id",id).put("operation",operationB)
                .put("survivorId",survivor).put("pid",android.os.Process.myPid()).put("startedElapsed",startedB).toString(2))
            report.put("passed",true).put("phase","complete")
        } finally {
            report.put("systemPins",pins)
            evidence.resolve("locked-undo-window.json").writeText(report.toString(2))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class LockedUndoWindowResumeTest : LockedUndoUi() {
    @Test fun newProcessKeepsSecondDeletionFinal() {
        val fixture=JSONObject(evidence.resolve("locked-undo-window-state.json").readText())
        val previous=fixture.getInt("pid");assertNotEquals(previous,android.os.Process.myPid())
        pin();assertFinalDeletion(fixture.getString("id"),fixture.getString("operation"),fixture.getString("survivorId"))
        assertTrue(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        evidence.resolve("locked-undo-window-resume.json").writeText(JSONObject().put("passed",true).put("previousPid",previous)
            .put("pid",android.os.Process.myPid()).put("systemPins",pins).put("contentsRecorded",false).toString(2))
    }
}
