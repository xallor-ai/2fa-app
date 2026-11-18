package com.xallor.app

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.*
import com.xallor.sync.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** Before Activity launch compare immutable ciphertext; then authenticate/read real staged data. */
@RunWith(AndroidJUnit4::class)
class RecoveryCutResumeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var ready:JSONObject
        lateinit var cut:String
        lateinit var candidate:File
        lateinit var selectorState:String
        @JvmStatic @BeforeClass fun inspectBeforeActivity() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug")
            cut=checkNotNull(InstrumentationRegistry.getArguments().getString("recoveryCut"))
            check(cut in setOf("before","after"))
            selectorState=RecoverySelectorFixture.state()
            val evidence=context.testEvidenceDirectory()
            ready=JSONObject(evidence.resolve("recovery-$cut-ready.json").readText())
            assertEquals(selectorState,ready.getString("selectorState"))
            assertNotEquals(ready.getInt("pid"),android.os.Process.myPid())
            val home=context.noBackupFilesDir
            val old=ready.getJSONObject("oldFiles")
            assertEquals(old.keys().asSequence().associateWith {old.getString(it)},RecoveryAccountChecks.oldSnapshot(home))
            candidate=home.resolve("vault-generations").resolve(ready.getString("candidateName"))
            check(java.util.UUID.fromString(candidate.name).toString()==candidate.name && candidate.isDirectory)
            val before=JSONObject(evidence.resolve("recovery-$cut-before-activation.json").readText())
            val actual=candidate.walkTopDown().filter {it.isFile}.associate {file ->file.relativeTo(candidate).invariantSeparatorsPath to
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}}
            val expected=before.getJSONObject("candidateFiles")
            assertEquals(expected.keys().asSequence().associateWith {expected.getString(it)},actual)
            if(cut=="before" && selectorState!="legacy") {
                if(selectorState=="missing") assertFalse(home.resolve("active-vault").exists())
                else assertArrayEquals(RecoverySelectorFixture.damagedBytes(),home.resolve("active-vault").readBytes())
                assertTrue(runCatching {VaultLocations(home.toPath()).current()}.isFailure)
            } else {
                val selected=VaultLocations(home.toPath()).current().directory.toFile()
                assertEquals(if(cut=="before") home else candidate,selected)
            }
            if(selectorState!="legacy") {
                val retained=if(selectorState=="missing") RecoverySelectorFixture.missingRecord() else RecoverySelectorFixture.retained(RecoverySelectorFixture.damagedBytes())
                assertArrayEquals(retained,candidate.resolve("retained-selection.bin").readBytes())
                assertFalse(JSONObject(home.resolve("key-envelope.json").readText()).getBoolean("locked"))
            }
            if(selectorState=="missing") {
                val previous=ready.getJSONObject("priorGeneration")
                val id=previous.getString("directory");check(java.util.UUID.fromString(id).toString()==id && id!=candidate.name)
                val prior=home.resolve("vault-generations").resolve(id);check(prior.isDirectory)
                val hashes=previous.getJSONObject("files")
                assertEquals(hashes.keys().asSequence().associateWith {hashes.getString(it)},RecoveryAccountChecks.oldSnapshot(prior))
                val record=JSONObject(prior.resolve("key-envelope.json").readText());assertFalse(record.getBoolean("locked"))
                KeyStore.getInstance("AndroidKeyStore").apply {load(null);assertTrue(containsAlias(record.getString("alias")))}
            }
            val oldAlias=JSONObject(home.resolve("key-envelope.json").readText()).getString("alias")
            val newAlias=JSONObject(candidate.resolve("key-envelope.json").readText()).getString("alias")
            assertNotEquals(oldAlias,newAlias)
            KeyStore.getInstance("AndroidKeyStore").apply {load(null);assertEquals(selectorState!="legacy",containsAlias(oldAlias));assertTrue(containsAlias(newAlias))}
        }
    }
    @Test fun newProcessRespectsAtomicSelectorAndRetainsBothCiphertextSets() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val evidence=context.testEvidenceDirectory()
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selector=By.pkg(Pattern.compile("com\\.android\\.(settings|systemui)")).clazz("android.widget.EditText")
        var pins=0
        fun pin() {
            val field=device.wait(Until.findObject(selector),20000)
            assertNotNull("Actual system PIN required after recovery cut",field)
            field!!.text="123456";device.pressEnter();pins++
            assertTrue(device.wait(Until.gone(selector),20000))
        }
        if(cut=="after") {pin();rule.awaitHomeToken("recovered-alias");rule.onNodeWithText("unavailable-original").assertDoesNotExist()}
        else {
            val message=if(selectorState!="legacy") "保险库位置记录无效，原有文件已保留。恢复时需要系统验证" else "设备密钥不可用，请从备份恢复"
            rule.waitUntil(20000) {rule.onAllNodesWithText(message).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()}
            rule.onNodeWithText("知道了").performClick()
        }
        lateinit var model:VaultViewModel
        rule.activityRule.scenario.onActivity {model=ViewModelProvider(it)[VaultViewModel::class.java]}
        assertTrue(model.state.value.appLock)
        assertFalse(model.accounts.state.value.unlocked);assertNull(model.accounts.state.value.info)
        if(cut=="before") {
            assertTrue(model.state.value.locked);assertTrue(model.state.value.recoveryAvailable)
            assertTrue(model.state.value.tokens.isEmpty());assertTrue(model.state.value.groups.isEmpty())
        } else {assertFalse(model.state.value.locked);assertEquals(1,model.state.value.tokens.size)}
        val opened=CompletableFuture<ByteArray>()
        rule.runOnIdle {
            val wrapper=if(cut=="after") model.keyProtection else DeviceVaultKey(context,candidate)
            wrapper.open(rule.activity,true) {it.fold(opened::complete,opened::completeExceptionally)}
        }
        pin();val key=opened.get(15,TimeUnit.SECONDS)
        try {LocalVaultRepository(candidate.toPath(),key).use {repository ->
            repository.initialize();repository.readLocal().use {document ->
                val token=document.entries.single()
                assertEquals(ready.getString("tokenId"),token.id);assertEquals("GitHub",token.issuer)
                assertEquals("restored-credential",token.accountLabel);assertEquals("recovered-alias",token.accountAlias)
                assertEquals(ready.getString("groupId"),token.groupId);assertEquals("github",token.iconId)
                assertEquals(OtpParameters(OtpAlgorithm.SHA512,8,45),token.parameters)
                token.secret.useBytes {assertArrayEquals(ByteArray(20) {9},it)}
                assertEquals(ready.getString("groupId"),document.groups.single().id);assertEquals("Recovered Group",document.groups.single().name)
                assertTrue(document.deletions.isEmpty());assertNull(document.pendingUndo)
                assertNull(repository.journal.status().scope);assertNull(repository.journal.status().pendingOperation)
            }
        }} finally {key.fill(0)}
        if(cut=="before" && selectorState!="legacy") assertTrue(runCatching {VaultLocations(context.noBackupFilesDir.toPath()).current()}.isFailure)
        else assertEquals(if(cut=="before") context.noBackupFilesDir else candidate,VaultLocations(context.noBackupFilesDir.toPath()).current().directory.toFile())
        if(selectorState!="legacy") {
            // A readable, unprotected legacy wrapper makes fallback genuinely
            // possible. Inspect it without changing the production model/selector.
            val oldOpened=CompletableFuture<ByteArray>()
            rule.runOnIdle {
                val wrapper=DeviceVaultKey(context,context.noBackupFilesDir)
                assertFalse(wrapper.requiresAuthentication)
                wrapper.open(rule.activity,false) {it.fold(oldOpened::complete,oldOpened::completeExceptionally)}
            }
            val oldKey=oldOpened.get(5,TimeUnit.SECONDS)
            try {LocalVaultRepository(context.noBackupFilesDir.toPath(),oldKey).use {repository ->
                repository.initialize();repository.readLocal().use {document ->
                    val token=document.entries.single();assertEquals("unavailable-original",token.accountLabel)
                    val expected=com.xallor.otp.Base32.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
                    try {token.secret.useBytes {assertArrayEquals(expected,it)}} finally {expected.fill(0)}
                    assertEquals(OtpParameters(OtpAlgorithm.SHA1,6,30),token.parameters)
                }
            }} finally {oldKey.fill(0)}
            assertTrue(model.state.value.appLock)
            assertTrue(model.state.value.tokens.none {it.account=="unavailable-original"})
            rule.onNodeWithText("unavailable-original").assertDoesNotExist()
            if(selectorState=="missing") {
                val previous=ready.getJSONObject("priorGeneration")
                val directory=context.noBackupFilesDir.resolve("vault-generations").resolve(previous.getString("directory"))
                val openedPrior=CompletableFuture<ByteArray>()
                rule.runOnIdle {
                    val wrapper=DeviceVaultKey(context,directory);assertFalse(wrapper.requiresAuthentication)
                    wrapper.open(rule.activity,false) {it.fold(openedPrior::complete,openedPrior::completeExceptionally)}
                }
                val priorKey=openedPrior.get(5,TimeUnit.SECONDS)
                try {LocalVaultRepository(directory.toPath(),priorKey).use {repository ->
                    repository.initialize();repository.readLocal().use {document ->
                        val token=document.entries.single();assertEquals("prior-selected",token.accountLabel)
                        token.secret.useBytes {assertArrayEquals(ByteArray(20) {7},it)}
                    }
                }} finally {priorKey.fill(0)}
                val hashes=previous.getJSONObject("files")
                assertEquals(hashes.keys().asSequence().associateWith {hashes.getString(it)},RecoveryAccountChecks.oldSnapshot(directory))
                assertTrue(model.state.value.tokens.none {it.account=="prior-selected"});rule.onNodeWithText("prior-selected").assertDoesNotExist()
            }
            if(cut=="before") {
                if(selectorState=="missing") assertFalse(context.noBackupFilesDir.resolve("active-vault").exists())
                else assertArrayEquals(RecoverySelectorFixture.damagedBytes(),context.noBackupFilesDir.resolve("active-vault").readBytes())
                assertTrue(runCatching {VaultLocations(context.noBackupFilesDir.toPath()).current()}.isFailure)
            } else assertEquals(candidate,VaultLocations(context.noBackupFilesDir.toPath()).current().directory.toFile())
        }
        val old=ready.getJSONObject("oldFiles")
        assertEquals(old.keys().asSequence().associateWith {old.getString(it)},RecoveryAccountChecks.oldSnapshot(context.noBackupFilesDir))
        if(cut=="after") {
            rule.activityRule.scenario.onActivity {it.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
            try {
                rule.waitForIdle()
                captureVisibleScreenshot(device,evidence.resolve("recovery-$cut-resume.png"))
            } finally {rule.activityRule.scenario.onActivity {it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}}
        }
        evidence.resolve("recovery-$cut-resume.json").writeText(JSONObject().put("passed",true).put("cut",cut)
            .put("selectorState",selectorState).put("readableLegacyVerified",selectorState!="legacy").put("readablePriorVerified",selectorState=="missing")
            .put("pid",android.os.Process.myPid()).put("previousPid",ready.getInt("pid"))
            .put("systemPins",pins).put("oldCiphertextPreserved",true).put("stagedCiphertextPreservedBeforeLaunch",true)
            .put("selectedCandidate",cut=="after").put("screenshotCaptured",cut=="after").put("actualKeystoreAndDocumentVerified",true).toString())
    }
}

/** No Activity: may run even when an interrupted recovery left no usable old device key. */
@RunWith(AndroidJUnit4::class)
class RecoveryCutCleanupTest {
    @Test fun removeOnlyOwnedPublicBackupFixture() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="com.xallor.app.debug")
        val cut=checkNotNull(InstrumentationRegistry.getArguments().getString("recoveryCut"))
        check(cut in setOf("before","after"))
        val metadata=context.testEvidenceDirectory().resolve("recovery-$cut-fixture.json")
        if(metadata.isFile) {
            val ready=JSONObject(metadata.readText());val uri=Uri.parse(ready.getString("fixtureUri"))
            check(uri.scheme=="content" && uri.authority=="media" && Regex("/(external|external_primary)/downloads/[0-9]+").matches(checkNotNull(uri.path)))
            val name=ready.getString("fixtureFilename");check(Regex("xallor-recovery-[0-9a-f-]{36}\\.xallor").matches(name))
            checkNotNull(context.contentResolver.query(uri,arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)).use {cursor ->
                if(cursor.moveToFirst()) {assertEquals(name,cursor.getString(0));assertEquals(1,context.contentResolver.delete(uri,null,null))}
            }
            checkNotNull(context.contentResolver.query(uri,arrayOf(android.provider.MediaStore.MediaColumns._ID),null,null,null)).use {assertEquals(0,it.count)}
        }
        context.testEvidenceDirectory().resolve("recovery-$cut-cleanup.json").writeText(JSONObject().put("passed",true)
            .put("fixtureTracked",metadata.isFile).put("fixtureRemoved",metadata.isFile).toString())
    }
}
