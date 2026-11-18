package com.xallor.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.model.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.VaultDocument
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CloudRecoveryCutTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        @JvmStatic @BeforeClass fun configure() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            check(InstrumentationRegistry.getArguments().getString("cloudSync") in setOf("enabled","disabled"))
            check(InstrumentationRegistry.getArguments().getString("cloudMethod", "password") in setOf("password","email-recovery-key"))
            val fixture=JSONObject(context.filesDir.resolve("account-http-input.json").readText())
            context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",RecoverySelectorFixture.state()=="legacy")
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getInt("heldHeadPort")}").commit()
        }
    }
    @Test fun interruptRealCloudRecoveryCommit() {
        val h=CloudKeyRecoveryChecks(rule)
        try {
            h.peer {api,session,root ->
                val head=api.syncHead(session.accessToken,session.account.scope).execute()
                val proof=root.managementProof().use {it.useBytes(WireBytes::encode)}
                api.authorizeSync(session.accessToken,SyncAuthorize(head.version.generation,head.version.epoch,proof),session.account.scope).execute()
                val group=com.xallor.vault.TokenGroup(UUID(0,2).toString(),"Cloud Group")
                SyncDocument(VaultDocument(listOf(TokenEntry("GitHub","cloud-original",SecretBytes(ByteArray(20) {9}),
                    OtpParameters(OtpAlgorithm.SHA512,8,45),UUID(0,1).toString(),"cloud-alias",group.id,"github")),listOf(group)),
                    setOf(UUID(0,3).toString())).use {document ->
                    api.writeSnapshot(session.accessToken,SyncEncryption.prepare(document,root,head.version),session.account.scope).execute()
                }
            }
            val selectorState=RecoverySelectorFixture.state()
            rule.onNodeWithContentDescription("添加令牌").performClick();h.tap("手动输入");if(selectorState=="legacy") h.pin()
            h.fillToken("lost-local");h.tap("保存令牌");rule.awaitHomeToken("lost-local")
            val home=h.context.noBackupFilesDir;val oldModel=h.model()
            h.device.pressHome();h.waitFor {!oldModel.state.value.busy && (selectorState!="legacy" || oldModel.state.value.locked)}
            val oldFiles=RecoveryAccountChecks.oldSnapshot(home)
            val alias=JSONObject(home.resolve("key-envelope.json").readText()).getString("alias")
            check(Regex("xallor-vault-[0-9a-f-]{36}").matches(alias))
            if(selectorState=="legacy") {
                KeyStore.getInstance("AndroidKeyStore").apply {load(null);deleteEntry(alias);assertFalse(containsAlias(alias))}
                h.returnToApp();h.visible("设备密钥不可用，请从备份恢复");h.tap("知道了")
            } else CloudSelectionCutFixture.makeUnreadable(h,rule)
            h.tap("从云端恢复")
            val method=InstrumentationRegistry.getArguments().getString("cloudMethod", "password")
            if(method=="email-recovery-key") h.emailRecoveryPreview() else h.passwordPreview()
            assertEquals(oldFiles,RecoveryAccountChecks.oldSnapshot(home))
            val enabled=InstrumentationRegistry.getArguments().getString("cloudSync")!="disabled"
            if(!enabled) rule.onNodeWithContentDescription("恢复后账号同步").performScrollTo().performClick()
            assertEquals(enabled,h.model().cloudRecovery.state.value.syncEnabled)
            var head:SyncHead?=null
            h.peer {api,session,_ ->head=api.syncHead(session.accessToken,session.account.scope).execute()}
            val extra=JSONObject().put("head",JSONObject(AuthJson.json.encodeToString(SyncHead.serializer(),checkNotNull(head))))
                .put("syncEnabled",enabled).put("method",method)
            if(method=="email-recovery-key") extra.put("identityOnlyRejected",true).put("wrongRecoveryKeyRejected",true)
            val cut=checkNotNull(InstrumentationRegistry.getArguments().getString("recoveryCut"))
            RecoveryCutScenario.interrupt(h.context,cut,h::tap,h::pin,h::model,oldFiles,"","",UUID(0,1).toString(),UUID(0,2).toString(),
                source="cloud",extraReady=extra,restoreAction="恢复令牌") {h.pins}
        } catch(failure:Throwable) {
            h.context.testEvidenceDirectory().resolve("cloud-cut-failure.json").writeText(JSONObject().put("type",failure.javaClass.name).put("pins",h.pins).toString())
            throw failure
        }
    }
}
