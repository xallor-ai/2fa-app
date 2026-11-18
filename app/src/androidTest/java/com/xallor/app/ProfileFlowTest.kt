package com.xallor.app

import android.graphics.Bitmap
import android.view.WindowManager
import android.view.WindowInsets
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.xallor.account.AccountKeys
import com.xallor.app.scanner.QrFrames
import com.xallor.client.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.ProfileMetadata
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Explicit live public API probe, not default deterministic CI. QR uses a public fixture seed;
 * cloud metadata change below is controlled and is NOT an actual GitHub account rename. */
@RunWith(AndroidJUnit4::class)
class ProfileFlowTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private lateinit var model: VaultViewModel
    private val fieldReadiness = mutableListOf<JsonObject>()
    companion object {
        lateinit var fixture: JsonObject
        @JvmStatic @BeforeClass fun configure() {
            check(InstrumentationRegistry.getArguments().getString("allowPublicGitHub")=="true")
            check(BuildConfig.PROFILE_EXTENSIONS) { "This explicit live probe requires profile extensions" }
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit())
        }
    }
    private fun waitFor(timeout: Long=60000,condition: ()->Boolean)=rule.waitUntil(timeout,condition)
    private fun tap(text: String)=rule.onNode(hasText(text) and hasClickAction())
        .let {if(text=="保存令牌") it.performScrollTo() else it}.performClick()
    private fun field(name: String,value: String) {
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            // Opening a protected page completes after the asynchronous vault load.
            // Compose idle alone does not mean that navigation has reached the form.
            waitFor(15000) { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().size == 1 }
            rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed().performTextReplacement(value)
        } catch (failure: Throwable) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            context.testEvidenceDirectory().resolve("profile-field-failure.json").writeText(buildJsonObject {
                put("expectedField", name); put("elapsedMillis", android.os.SystemClock.elapsedRealtime()-started)
                put("vaultBusy", model.state.value.busy); put("vaultLocked", model.state.value.locked)
                put("vaultHasError", model.state.value.error != null)
                put("failureType", failure.javaClass.name)
                // No field values, credentials, secrets or complete semantics tree.
            }.toString())
            throw failure
        }
        fieldReadiness += buildJsonObject {
            put("field", name); put("elapsedMillis", android.os.SystemClock.elapsedRealtime()-started)
        }
    }

    @Test fun standardScanUsesLivePublicLookupAutoSyncsAndRemoteCacheDoesNotResetEditor() {
        rule.activityRule.scenario.onActivity {model=ViewModelProvider(it)[VaultViewModel::class.java]}
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入")
        field("服务名称","Example");field("账号名称","bootstrap");field("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");tap("保存令牌")
        waitFor {model.state.value.tokens.size==1 && !model.state.value.busy}
        tap("设置");tap("登录/注册");waitFor {model.accounts.state.value.ready}
        field("邮箱",fixture.getValue("email").jsonPrimitive.content)
        field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
        waitFor {model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus=="current"}
        rule.onNodeWithContentDescription("返回").performClick();tap("令牌")
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("扫码")
        // Production raster decoder, injected only at the camera-analyzer callback boundary.
        val uri="otpauth://totp/GitHub:octocat?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&digits=6&period=30"
        val matrix=MultiFormatWriter().encode(uri,BarcodeFormat.QR_CODE,720,720)
        val pixels=ByteArray(720*720){if(matrix[it%720,it/720]) 0 else 255.toByte()}
        val decoded=try {QrFrames.decode(pixels,720,720)} finally {pixels.fill(0)}
        assertEquals(uri,decoded)
        rule.runOnIdle {model.acceptScan(checkNotNull(decoded),model.state.value.importGeneration)}
        waitFor {rule.onAllNodesWithText("预览导入").fetchSemanticsNodes().isNotEmpty()}
        tap("导入所选令牌")
        waitFor(90000) {model.state.value.tokens.any {it.originalAccount=="octocat" && it.automaticAccount=="octocat"}}
        val id=model.state.value.tokens.single {it.originalAccount=="octocat"}.id
        var originalUri:String?=null
        rule.runOnIdle {originalUri=model.uri(id);assertTrue(model.token(id)!!.accountAlias.isNullOrBlank())}

        val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        try {AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use {peer->
            val email=fixture.getValue("email").jsonPrimitive.content
            val parameters=peer.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope,parameters.password,password).use {derived->
                val session=derived.authenticationMaterial().use {it.useBytes {raw->peer.passwordLogin(PasswordLogin(email,WireBytes.encode(raw)),parameters.scope).execute()}}
                derived.unlock(peer.keys(session.accessToken,parameters.scope).execute().bundle).use {root->
                    waitFor {
                        SyncEncryption.open(peer.syncSnapshot(session.accessToken,parameters.scope).execute(),root).use {cloud->
                            cloud.vault.entries.find {it.id==id}?.let {ProfileMetadata.read(cloud.vault,it)?.remoteId=="583231"} ?: false
                        }
                    }
                    rule.onNodeWithText("GitHub").performClick()
                    field("账号名称","my-draft")
                    val snapshot=peer.syncSnapshot(session.accessToken,parameters.scope).execute()
                    val proof=root.managementProof().use {it.useBytes(WireBytes::encode)}
                    peer.authorizeSync(session.accessToken,SyncAuthorize(snapshot.head.version.generation,snapshot.head.version.epoch,proof),parameters.scope).execute()
                    SyncEncryption.open(snapshot,root).use {cloud->
                        val entry=cloud.vault.entries.first {it.id==id}
                        val binding=checkNotNull(ProfileMetadata.read(cloud.vault,entry))
                        assertEquals("583231",binding.remoteId)
                        ProfileMetadata.put(cloud.vault,id,binding.copy(login="remote-fixture",fetchedAt=System.currentTimeMillis())).use {changed->
                            SyncDocument(changed.copyOwned(),cloud.deletedGroups).use {document->
                                peer.writeSnapshot(session.accessToken,SyncEncryption.prepare(document,root,snapshot.head.version),parameters.scope).execute()
                            }
                        }
                    }
                    waitFor {model.state.value.tokens.first {it.id==id}.automaticAccount=="remote-fixture"}
                    rule.onNodeWithContentDescription("账号名称").assertTextContains("my-draft")
                    rule.onNodeWithText("保存更改").performScrollTo().performClick()
                    waitFor {model.state.value.tokens.first {it.id==id}.account=="my-draft" && !model.state.value.busy}
                    rule.onNodeWithContentDescription("搜索账号").performTextReplacement("REMOTE-FIXTURE")
                    rule.onNodeWithText("my-draft").assertIsDisplayed()
                    rule.onNodeWithText("GitHub").performClick();field("账号名称","")
                    rule.onNodeWithText("保存更改").performScrollTo().performClick()
                    waitFor {model.state.value.tokens.first {it.id==id}.account=="remote-fixture" && !model.state.value.busy}
                    rule.runOnIdle {assertTrue(model.token(id)!!.accountAlias.isNullOrBlank());assertEquals(originalUri,model.uri(id))}
                    peer.logout(session.accessToken).execute()
                }
            }
        }} finally {password.fill('\u0000')}
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val output=context.testEvidenceDirectory()
        rule.activityRule.scenario.onActivity {
            it.window.insetsController?.hide(WindowInsets.Type.ime())
            it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        rule.waitForIdle()
        try {output.resolve("profile-flow.png").outputStream().use {
            // The text-selection toolbar is another Compose root; target the actual home window.
            assertTrue(rule.onNode(isRoot() and hasAnyDescendant(hasContentDescription("搜索账号")))
                .captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it))
        }} finally {rule.activityRule.scenario.onActivity {it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
        output.resolve("profile-flow.json").writeText(buildJsonObject {
            put("passed",true);put("livePublicGitHubLookup",true);put("syntheticQrSeed",true)
            put("automaticEncryptedUpload",true);put("controlledCloudMetadataChange",true)
            put("draftPreserved",true);put("cachedNameSearchBehindAlias",true);put("clearAliasRestoresCache",true)
            put("originalUriUnchanged",true);put("physicalCameraVerified",false);put("realGitHubRenameVerified",false)
            put("fieldReadiness", JsonArray(fieldReadiness))
        }.toString())
    }
}
