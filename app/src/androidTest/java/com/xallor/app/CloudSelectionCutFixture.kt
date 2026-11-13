package com.xallor.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.*
import com.xallor.sync.*
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Readable real old keys distinguish selector corruption from key-loss recovery. */
internal object CloudSelectionCutFixture {
    const val message="保险库位置记录无效，原有文件已保留。恢复时需要系统验证"
    private fun alias(file:File)=JSONObject(file.readText()).getString("alias").also {
        check(Regex("xallor-vault-[0-9a-f-]{36}").matches(it))
    }
    private fun hashes(value:JSONObject)=value.keys().asSequence().associateWith {value.getString(it)}
    private fun prior(home:File,ready:JSONObject):File {
        val id=ready.getJSONObject("priorGeneration").getString("directory")
        check(UUID.fromString(id).toString()==id && id!=ready.getString("candidateName"))
        return home.resolve("vault-generations").resolve(id).also {check(it.isDirectory)}
    }
    fun makeUnreadable(h:CloudKeyRecoveryChecks,rule:ComposeContentTestRule) {
        val state=RecoverySelectorFixture.state();check(state!="legacy")
        val home=h.context.noBackupFilesDir
        assertFalse(JSONObject(home.resolve("key-envelope.json").readText()).getBoolean("locked"))
        KeyStore.getInstance("AndroidKeyStore").apply {load(null);assertTrue(containsAlias(alias(home.resolve("key-envelope.json"))))}
        if(state=="missing") {
            h.returnToApp();rule.awaitHomeToken("lost-local")
            val previous=PriorGenerationFixture.create(h.context,h.activity())
            h.context.startActivity(Intent(h.context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            rule.awaitHomeToken("prior-selected")
            assertEquals(previous.toPath(),VaultLocations(home.toPath()).current().directory)
            assertFalse(h.model().keyProtection.requiresAuthentication)
            PriorGenerationFixture.record(h.context,previous)
            h.device.pressHome();Files.delete(home.resolve("active-vault").toPath())
        } else Files.write(home.resolve("active-vault").toPath(),RecoverySelectorFixture.damagedBytes())
        h.context.startActivity(Intent(h.context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        h.visible(message);h.tap("知道了")
        val host=h.activity();val model=h.model()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {model.setLock(host,false)}
        assertTrue(model.state.value.appLock);assertTrue(model.state.value.tokens.isEmpty())
        assertFalse(model.keyProtection.requiresAuthentication)
        assertTrue(runCatching {VaultLocations(home.toPath()).current()}.isFailure)
    }
    fun inspectBeforeActivity(context:Context,ready:JSONObject,candidate:File,cut:String) {
        val home=context.noBackupFilesDir;val state=RecoverySelectorFixture.state()
        assertEquals(state,ready.getString("selectorState"))
        if(cut=="before" && state!="legacy") assertTrue(runCatching {VaultLocations(home.toPath()).current()}.isFailure)
        else assertEquals(if(cut=="before") home else candidate,VaultLocations(home.toPath()).current().directory.toFile())
        if(state!="legacy") {
            val saved=if(state=="missing") RecoverySelectorFixture.missingRecord() else RecoverySelectorFixture.retained(RecoverySelectorFixture.damagedBytes())
            assertArrayEquals(saved,candidate.resolve("retained-selection.bin").readBytes())
            assertFalse(JSONObject(home.resolve("key-envelope.json").readText()).getBoolean("locked"))
        }
        val oldAlias=alias(home.resolve("key-envelope.json"));val newAlias=alias(candidate.resolve("key-envelope.json"))
        assertNotEquals(oldAlias,newAlias)
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null);assertEquals(state!="legacy",containsAlias(oldAlias));assertTrue(containsAlias(newAlias))
            if(state=="missing") assertTrue(containsAlias(alias(prior(home,ready).resolve("key-envelope.json"))))
        }
        if(state=="missing") assertEquals(hashes(ready.getJSONObject("priorGeneration").getJSONObject("files")),RecoveryAccountChecks.oldSnapshot(prior(home,ready)))
    }
    fun inspectReadableOldVaults(h:CloudKeyRecoveryChecks,rule:ComposeContentTestRule,ready:JSONObject,candidate:File,cut:String) {
        val state=RecoverySelectorFixture.state();if(state=="legacy") return
        val home=h.context.noBackupFilesDir
        fun read(directory:File,name:String,issuer:String,seed:Byte) {
            val opened=CompletableFuture<ByteArray>()
            val host=h.activity()
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val wrapper=DeviceVaultKey(h.context,directory);assertFalse(wrapper.requiresAuthentication)
                wrapper.open(host,false) {it.fold(opened::complete,opened::completeExceptionally)}
            }
            val key=opened.get(5,TimeUnit.SECONDS)
            try {LocalVaultRepository(directory.toPath(),key).use {repository ->
                repository.initialize();repository.readLocal().use {document ->
                    val token=document.entries.single();assertEquals(name,token.accountLabel);assertEquals(issuer,token.issuer)
                    assertEquals(OtpParameters(OtpAlgorithm.SHA1,6,30),token.parameters)
                    token.secret.useBytes {assertArrayEquals(ByteArray(20) {seed},it)}
                    assertNull(token.accountAlias);assertNull(token.groupId);assertTrue(document.groups.isEmpty())
                    assertTrue(document.deletions.isEmpty());assertNull(document.pendingUndo)
                }
            }} finally {key.fill(0)}
            rule.onNodeWithText(name).assertDoesNotExist();assertTrue(h.model().state.value.tokens.none {it.account==name})
        }
        read(home,"lost-local","Local Fixture",31)
        if(state=="missing") {
            val previous=prior(home,ready);read(previous,"prior-selected","Prior Fixture",7)
            assertEquals(hashes(ready.getJSONObject("priorGeneration").getJSONObject("files")),RecoveryAccountChecks.oldSnapshot(previous))
        }
        assertTrue(h.model().state.value.appLock)
        assertEquals(hashes(ready.getJSONObject("oldFiles")),RecoveryAccountChecks.oldSnapshot(home))
        if(cut=="before") {
            val selector=RecoverySelectorFixture.sample(home)
            if(state=="missing") assertFalse(selector.exists) else assertArrayEquals(RecoverySelectorFixture.damagedBytes(),selector.bytes)
            assertTrue(runCatching {VaultLocations(home.toPath()).current()}.isFailure)
        } else assertEquals(candidate.toPath(),VaultLocations(home.toPath()).current().directory)
    }
}
