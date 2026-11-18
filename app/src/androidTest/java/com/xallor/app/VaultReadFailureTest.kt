package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.model.OtpAlgorithm
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Corrupt only the dedicated debug fixture's encrypted manifest, then exercise
 * the same queued read path used after external/profile/sync changes. No fake DB. */
@RunWith(AndroidJUnit4::class)
class VaultReadFailureTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {@JvmStatic @BeforeClass fun reset()=BackupFlowTest.resetDedicatedDebugFixture()}

    @Test fun failedReloadDiscardsOwnedSecretsAndAllPresentationStateWithoutOverwritingFiles() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="com.xallor.app.debug")
        val model=ViewModelProvider(rule.activity)[VaultViewModel::class.java]
        rule.runOnIdle {model.unlock(rule.activity)}
        rule.waitUntil(10000) {!model.state.value.busy}
        rule.runOnIdle {model.addManual("GitHub","read-failure-public","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",OtpAlgorithm.SHA1,6,"30") {}}
        rule.waitUntil(10000) {model.state.value.tokens.size==1 && !model.state.value.busy}
        val id=model.state.value.tokens.single().id
        val borrowed=checkNotNull(model.token(id))
        assertNotNull(model.codeForCopy(id))
        rule.onNodeWithText("read-failure-public",useUnmergedTree=true).assertIsDisplayed()
        val manifest=context.noBackupFilesDir.resolve("vault-state/state.bin")
        val tampered=manifest.readBytes().also {bytes->check(bytes.isNotEmpty());bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()}
        manifest.writeBytes(tampered)
        // Schedule the real production timer reload; bypass neither decode nor IO.
        rule.runOnIdle {VaultViewModel::class.java.getDeclaredField("pendingSyncRefresh").apply {isAccessible=true}.setBoolean(model,true)}
        rule.waitUntil(15000) {model.state.value.locked && model.state.value.error!=null}
        val state=model.state.value
        assertTrue(state.tokens.isEmpty());assertTrue(state.groups.isEmpty())
        assertNull(state.undoOperation);assertEquals(0L,state.undoRemainingMillis)
        assertNull(model.token(id));assertNull(model.codeForCopy(id))
        assertThrows(IllegalStateException::class.java) {borrowed.secret.useBytes {it.size}}
        assertArrayEquals(tampered,manifest.readBytes())
        assertTrue(model.keyProtection.exists)
        rule.onAllNodesWithText("read-failure-public",useUnmergedTree=true).assertCountEquals(0)
        // Retry with a new repository after both indices disappear. Remaining
        // ciphertext must not be treated as an empty new vault or collected.
        val objects=context.noBackupFilesDir.resolve("vault-state/objects")
        val retained=checkNotNull(objects.listFiles()).associate {it.name to it.readBytes()}
        assertTrue(retained.isNotEmpty())
        assertTrue(manifest.delete())
        val ready=context.noBackupFilesDir.resolve("vault-state/ready.bin")
        assertTrue(ready.delete())
        rule.runOnIdle {model.unlock(rule.activity)}
        rule.waitUntil(15000) {!model.state.value.busy}
        assertTrue(model.state.value.locked);assertTrue(model.state.value.recoveryAvailable)
        assertEquals("保险库无法读取，原有文件已保留",model.state.value.error)
        assertTrue(model.state.value.tokens.isEmpty());assertNull(model.codeForCopy(id))
        assertFalse(manifest.exists());assertFalse(ready.exists())
        assertEquals(retained.keys,checkNotNull(objects.listFiles()).map {it.name}.toSet())
        retained.forEach {(name,bytes)->assertArrayEquals(bytes,objects.resolve(name).readBytes())}
        rule.onNodeWithText("从备份恢复",useUnmergedTree=true).assertIsDisplayed()
        rule.onNodeWithText("从云端恢复",useUnmergedTree=true).assertIsDisplayed()
        context.testEvidenceDirectory().resolve("vault-read-failure.json").writeText(JSONObject()
            .put("passed",true).put("actualCiphertextTampered",true).put("filePreserved",true)
            .put("ownedSecretClosed",true).put("rowsCleared",true).put("copyUnavailable",true)
            .put("missingBothIndicesRejected",true).put("originalObjectsPreserved",true).put("recoveryEntriesVisible",true)
            .put("systemAuthenticationVerified",false).toString(2))
    }
}
