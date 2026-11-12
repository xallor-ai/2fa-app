package com.xallor.app

import android.app.KeyguardManager
import android.os.Process
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.sync.LocalVaultRepository
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Checks exact ciphertext inventory BEFORE Activity/VM creation, then real PIN and production reads. */
@RunWith(AndroidJUnit4::class)
class DeleteCommitCutResumeTest : LockedUndoUi() {
    companion object {
        private lateinit var witness:JSONObject
        @JvmStatic @BeforeClass fun preActivity() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug")
            witness=JSONObject(context.testEvidenceDirectory().resolve("delete-cut-${deletionCut()}-witness.json").readText())
            check(witness.getBoolean("passed") && witness.getString("cut")==deletionCut())
            check(witness.getInt("pid")!=Process.myPid())
            assertEquals(DeletionCutFiles.decode(witness.getJSONObject("files")),DeletionCutFiles.snapshot(context.noBackupFilesDir))
            assertEquals(witness.getString("keyEnvelopeSha"),DeletionCutFiles.digest(context.noBackupFilesDir.resolve("key-envelope.json")))
            check(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            DeletionCutFiles.write(context.testEvidenceDirectory().resolve("delete-cut-${deletionCut()}-preflight.json"),
                JSONObject().put("passed",true).put("pid",Process.myPid()).put("previousPid",witness.getInt("pid")).put("matchedBeforeActivity",true))
        }
    }
    private fun repository()=VaultViewModel::class.java.getDeclaredField("store").apply {isAccessible=true}.get(model) as LocalVaultRepository
    @Test fun protectedRestartKeepsCorrectIndexAndNormalWriteCollectsStagedOrphans() {
        val cut=deletionCut();val id=witness.getString("id");val survivor=witness.getString("survivorId")
        pin()
        if(cut=="before") {
            assertOriginalProtectedPair(id,survivor)
            assertEquals(witness.getLong("baselineRevision"),rule.runOnIdle {repository().journal.status().localRevision})
        } else assertFinalDeletion(id,witness.getString("operation"),survivor)
        rule.onNodeWithContentDescription("添加令牌").performClick();rule.onNodeWithText("手动输入").performClick()
        rule.waitUntil(15000) {rule.onAllNodesWithContentDescription("服务名称").fetchSemanticsNodes().size==1}
        rule.onNodeWithContentDescription("服务名称").performTextInput("Proton")
        rule.onNodeWithContentDescription("账号名称").performTextInput("post-cut-user")
        rule.onNodeWithContentDescription("密钥").performTextInput("AEBAGBAFAYDQQCIKBMGA2DQPCAIREEYU")
        rule.onNodeWithText("保存令牌").performScrollTo().performClick();rule.awaitHomeToken("post-cut-user")
        inspect {
            val doc=checkNotNull(it)
            assertEquals(if(cut=="before") 3 else 2,doc.entries.size)
            assertEquals(survivor,doc.entries.single {e->e.accountLabel=="lock-survivor"}.id)
            assertEquals("Proton",doc.entries.single {e->e.accountLabel=="post-cut-user"}.issuer)
            assertNull(doc.pendingUndo)
            if(cut=="before") {assertEquals(id,doc.entries.single {e->e.accountLabel=="lock-undo-user"}.id);assertTrue(doc.deletions.isEmpty())}
            else {assertTrue(doc.entries.none {e->e.id==id});assertEquals(witness.getString("operation"),doc.deletions.single().operationId)}
        }
        val now=DeletionCutFiles.snapshot(context.noBackupFilesDir)
        assertTrue(now.keys.none {it.startsWith(".state.bin-")})
        if(cut=="before") {
            val staged=witness.getJSONArray("newObjects")
            for(index in 0 until staged.length()) assertFalse(now.containsKey(staged.getString(index)))
        }
        DeletionCutFiles.write(evidence.resolve("delete-cut-$cut-resume.json"),JSONObject().put("passed",true).put("cut",cut)
            .put("previousPid",witness.getInt("pid")).put("pid",Process.myPid()).put("systemPins",pins)
            .put("normalUiMutationCompleted",true).put("preActivityFilesMatched",true).put("stagedOrphansRemoved",cut=="before")
            .put("contentsRecorded",false))
    }
}
