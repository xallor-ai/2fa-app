package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.security.DeviceVaultKey
import com.xallor.protocol.*
import com.xallor.sync.VaultLocations
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CloudRecoveryCutResumeTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var ready:JSONObject;lateinit var candidate:File;lateinit var cut:String
        @JvmStatic @BeforeClass fun beforeActivity() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext;check(context.packageName=="com.xallor.app.debug")
            cut=checkNotNull(InstrumentationRegistry.getArguments().getString("recoveryCut"))
            ready=JSONObject(context.testEvidenceDirectory().resolve("recovery-$cut-ready.json").readText())
            assertEquals("cloud",ready.getString("recoverySource"));assertNotEquals(ready.getInt("pid"),android.os.Process.myPid())
            assertEquals(InstrumentationRegistry.getArguments().getString("cloudMethod", "password"),ready.getJSONObject("cloud").getString("method"))
            val home=context.noBackupFilesDir;candidate=home.resolve("vault-generations").resolve(ready.getString("candidateName"))
            check(java.util.UUID.fromString(candidate.name).toString()==candidate.name)
            val old=ready.getJSONObject("oldFiles")
            assertEquals(old.keys().asSequence().associateWith {old.getString(it)},RecoveryAccountChecks.oldSnapshot(home))
            val saved=JSONObject(context.testEvidenceDirectory().resolve("recovery-$cut-before-activation.json").readText()).getJSONObject("candidateFiles")
            val actual=candidate.walkTopDown().filter {it.isFile}.associate {file ->file.relativeTo(candidate).invariantSeparatorsPath to
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}}
            assertEquals(saved.keys().asSequence().associateWith {saved.getString(it)},actual)
            assertTrue(saved.has("account.bin"))
            CloudSelectionCutFixture.inspectBeforeActivity(context,ready,candidate,cut)
        }
    }
    @Test fun coldCloudAccountBaselineAndSyncPreferenceStayTogether() {
        val h=CloudKeyRecoveryChecks(rule);val enabled=ready.getJSONObject("cloud").getBoolean("syncEnabled")
        val head=AuthJson.json.decodeFromString(SyncHead.serializer(),ready.getJSONObject("cloud").getJSONObject("head").toString())
        if(cut=="after") {
            h.pin();rule.awaitHomeToken("cloud-alias")
            h.waitFor {h.model().accounts.state.value.ready && h.model().accounts.state.value.unlocked}
            assertEquals(h.fixture.getString("email"),h.model().accounts.state.value.info!!.email)
            assertEquals(enabled,h.model().accounts.state.value.syncEnabled)
            if(enabled) h.current() else h.waitFor {h.model().accounts.state.value.syncStatus=="paused"}
        } else {
            h.visible(if(RecoverySelectorFixture.state()=="legacy") "设备密钥不可用，请从备份恢复" else CloudSelectionCutFixture.message);h.tap("知道了")
            assertTrue(h.model().state.value.locked);assertTrue(h.model().state.value.tokens.isEmpty())
            assertNull(h.model().accounts.state.value.info);assertFalse(h.model().accounts.state.value.unlocked)
        }
        val future=CompletableFuture<ByteArray>();val model=h.model();val host=h.activity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val wrapper=if(cut=="after") model.keyProtection else DeviceVaultKey(h.context,candidate)
            wrapper.open(host,true) {it.fold(future::complete,future::completeExceptionally)}
        }
        h.pin();val key=future.get(15,TimeUnit.SECONDS)
        try {CloudCutAssertions.inspect(h.context,candidate,key,head,enabled,h.fixture,ready.getJSONObject("cloud").getString("method"))} finally {key.fill(0)}
        CloudSelectionCutFixture.inspectReadableOldVaults(h,rule,ready,candidate,cut)
        val marker=h.context.testEvidenceDirectory().resolve("recovery-$cut-inspected.json")
        val temporary=marker.toPath().resolveSibling(marker.name+".tmp")
        temporary.toFile().writeText(JSONObject().put("phase","recovery-$cut").put("stage","inspected").put("pid",android.os.Process.myPid())
            .put("recoverySource","cloud").put("syncEnabled",enabled).put("method",ready.getJSONObject("cloud").getString("method"))
            .put("selectorState",RecoverySelectorFixture.state()).put("readableLegacyVerified",RecoverySelectorFixture.state()!="legacy")
            .put("readablePriorVerified",RecoverySelectorFixture.state()=="missing").toString())
        java.nio.file.Files.move(temporary,marker.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        val started=android.os.SystemClock.elapsedRealtime()
        // Host observes a quiet window before authorizing the later UI mutation.
        rule.waitUntil(90000) {h.context.filesDir.resolve("cloud-cut-continue.txt").let {it.isFile && it.readText()=="continue"}}
        val wait=android.os.SystemClock.elapsedRealtime()-started
        if(!enabled || cut=="before") assertTrue(wait>=32000)
        var uploaded=false
        if(cut=="after") {
            if(!enabled) {
                h.tap("设置");h.tap(h.model().accounts.state.value.info!!.nickname)
                rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
                h.current();rule.onNodeWithContentDescription("返回").performClick();h.tap("令牌")
            }
            h.add("after-cloud-restore");h.current();h.verifyRemote(setOf("cloud-original","after-cloud-restore"));uploaded=true
        } else h.verifyRemote(setOf("cloud-original"))
        val old=ready.getJSONObject("oldFiles")
        assertEquals(old.keys().asSequence().associateWith {old.getString(it)},RecoveryAccountChecks.oldSnapshot(h.context.noBackupFilesDir))
        CloudSelectionCutFixture.inspectReadableOldVaults(h,rule,ready,candidate,cut)
        h.context.testEvidenceDirectory().resolve("recovery-$cut-cloud-resume.json").writeText(JSONObject().put("passed",true)
            .put("recoverySource","cloud").put("method",ready.getJSONObject("cloud").getString("method"))
            .put("selectorState",RecoverySelectorFixture.state()).put("readableLegacyVerified",RecoverySelectorFixture.state()!="legacy")
            .put("readablePriorVerified",RecoverySelectorFixture.state()=="missing")
            .put("cut",cut).put("pid",android.os.Process.myPid()).put("previousPid",ready.getInt("pid"))
            .put("restoredSyncEnabled",enabled).put("accountBundleRootSessionVerified",true).put("completeBaselineVerified",true)
            .put("actualCiphertextPreservedBeforeActivity",true).put("oldCiphertextPreserved",true)
            .put("quietWindowMillis",wait).put("continuedSync",uploaded).put("systemPins",h.pins).toString())
    }
}
