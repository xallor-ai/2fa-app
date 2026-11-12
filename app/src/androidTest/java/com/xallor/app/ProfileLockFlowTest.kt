package com.xallor.app

import android.app.KeyguardManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.xallor.account.AccountKeys
import com.xallor.app.scanner.QrFrames
import com.xallor.client.*
import com.xallor.protocol.*
import com.xallor.sync.SyncEncryption
import com.xallor.vault.ProfileMetadata
import kotlinx.coroutines.Job
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** Explicit public HTTPS, real backend/PIN and profile writer; only network timing is observed/gated. */
@RunWith(AndroidJUnit4::class)
class ProfileLockFlowTest : LockedUndoUi() {
    companion object {
        lateinit var fixture:JsonObject
        @JvmStatic @BeforeClass fun configure() {
            check(InstrumentationRegistry.getArguments().getString("allowPublicGitHub")=="true" && BuildConfig.PROFILE_EXTENSIONS)
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            check(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
            fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",true)
                .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("heldHeadPort").jsonPrimitive.int}").commit())
        }
    }
    private val calls=AtomicInteger()
    private val observations=mutableListOf<JSONObject>()
    private fun read(obj:Any,name:String):Any?=obj.javaClass.getDeclaredField(name).apply {isAccessible=true}.get(obj)
    private fun captured(obj:Any,className:String):Any=obj.javaClass.declaredFields.single {it.type.name==className}.apply {isAccessible=true}.get(obj)!!
    private fun waitFor(timeout:Long=30000,test:()->Boolean)=rule.waitUntil(timeout,test)
    private fun waitPlain(timeout:Long,test:()->Boolean) {
        val end=SystemClock.elapsedRealtime()+timeout
        while(!test()) {if(SystemClock.elapsedRealtime()>=end) throw IOException("Profile test barrier timed out");Thread.sleep(10)}
    }
    private fun tap(text:String) {val node=rule.onNode(hasText(text) and hasClickAction());if(!node.isDisplayed()) node.performScrollTo();node.performClick()}
    private fun field(name:String,value:String) {
        waitFor(15000) {rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().size==1}
        rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    }
    private fun control(path:String,method:String="GET"):JsonObject {
        val c=URL("http://127.0.0.1:${fixture.getValue("controlPort").jsonPrimitive.int}/$path").openConnection() as HttpURLConnection
        c.requestMethod=method;c.connectTimeout=5000;c.readTimeout=5000;c.setRequestProperty("Authorization","Bearer ${fixture.getValue("controlToken").jsonPrimitive.content}")
        return try {assertEquals(200,c.responseCode);Json.parseToJsonElement(c.inputStream.bufferedReader().use {it.readText()}).jsonObject} finally {c.disconnect()}
    }
    private fun scan(secret:String):String {
        val before=model.state.value.tokens.map {it.id}.toSet()
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("扫码")
        val uri="otpauth://totp/GitHub:octocat?secret=$secret&issuer=GitHub&digits=6&period=30"
        val matrix=MultiFormatWriter().encode(uri,BarcodeFormat.QR_CODE,720,720)
        val raster=ByteArray(720*720) {if(matrix[it%720,it/720]) 0 else 255.toByte()}
        val decoded=try {QrFrames.decode(raster,720,720)} finally {raster.fill(0)}
        assertTrue("Production raster decoder must recover the public URI",decoded==uri)
        rule.runOnIdle {model.acceptScan(checkNotNull(decoded),model.state.value.importGeneration)}
        visible("预览导入");tap("导入所选令牌")
        waitFor {model.state.value.tokens.size==before.size+1 && !model.state.value.busy}
        if(model.state.value.notice!=null) {visible("完成");tap("完成")}
        return model.state.value.tokens.single {it.id !in before}.id
    }
    @Test fun realPublicReplyCannotCommitAfterHomeLockAndFreshScanStillWorks() {
        var phase="bootstrap";var passed=false;var oldClient:OkHttpClient?=null;var clientField:java.lang.reflect.Field?=null;var transport:Any?=null
        val report=JSONObject().put("passed",false).put("proofVersion",1).put("contentsRecorded",false)
            .put("pid",Process.myPid()).put("uid",Process.myUid())
        try {
            rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入");pin()
            field("服务名称","Example");field("账号名称","bootstrap");field("密钥","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");tap("保存令牌");rule.awaitHomeToken("bootstrap")
            phase="login";tap("设置");tap("登录/注册")
            waitFor {model.accounts.state.value.ready}
            field("邮箱",fixture.getValue("email").jsonPrimitive.content);field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
            waitFor(60000) {model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus=="current"}
            rule.onNodeWithContentDescription("返回").performClick();tap("令牌")
            val hooks=rule.runOnIdle {read(model,"profileHooks")!!}
            val coordinator=captured(hooks,"com.xallor.profile.storage.ProfileCoordinator")
            val adapter=captured(hooks,"com.xallor.github.GitHubProfileAdapter")
            waitFor {model.accounts.state.value.ready && model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus=="current" && read(coordinator,"writer")!=null}
            val helper=JSONObject(evidence.resolve("profile-gate-ready.json").readText())
            assertEquals(Process.myUid(),helper.getInt("uid"));assertNotEquals(Process.myPid(),helper.getInt("pid"))
            val actualTransport=read(adapter,"transport")!!;transport=actualTransport
            val actualClientField=actualTransport.javaClass.getDeclaredField("client").apply {isAccessible=true};clientField=actualClientField
            val baseClient=actualClientField.get(actualTransport) as OkHttpClient;oldClient=baseClient
            val interceptor=Interceptor {chain->
                val request=chain.request();val n=calls.incrementAndGet()
                if(request.method!="GET" || request.url.scheme!="https" || request.url.host!="api.github.com" || request.url.encodedPath!="/users/octocat" || request.url.query!=null || request.header("Authorization")!=null || request.header("Cookie")!=null) throw IOException("Unexpected public profile request scope")
                if(n==1) {
                    evidence.resolve("profile-gate-trigger.txt").createNewFile()
                    waitPlain(1500) {evidence.resolve("profile-gate-held.json").isFile}
                }
                val response=chain.proceed(request)
                val row=JSONObject().put("request",n).put("status",response.code).put("tls",response.handshake!=null)
                    .put("network",response.networkResponse!=null).put("at",SystemClock.elapsedRealtime())
                if(response.code==200) runCatching {
                    val data=JSONObject(response.peekBody(65537).string())
                    row.put("remoteId",data.getLong("id").toString()).put("login",data.getString("login")).put("kind",data.getString("type"))
                }
                synchronized(observations) {observations+=row}
                response
            }
            // Application interception sees the decoded real response (including gzip),
            // without consuming/replacing the body delivered to the production adapter.
            val observed=baseClient.newBuilder().addInterceptor(interceptor).build()
            assertSame(baseClient.sslSocketFactory,observed.sslSocketFactory);assertSame(baseClient.hostnameVerifier,observed.hostnameVerifier)
            assertEquals(baseClient.certificatePinner,observed.certificatePinner);assertEquals(baseClient.cookieJar,observed.cookieJar)
            assertEquals(baseClient.callTimeoutMillis,observed.callTimeoutMillis);assertEquals(baseClient.readTimeoutMillis,observed.readTimeoutMillis)
            assertNull(baseClient.cache);assertSame(baseClient.cache,observed.cache)
            assertSame(baseClient.authenticator,observed.authenticator);assertSame(baseClient.proxyAuthenticator,observed.proxyAuthenticator)
            assertFalse(observed.followRedirects);assertFalse(observed.retryOnConnectionFailure)
            assertFalse(observed.followSslRedirects)
            report.put("clientSecuritySettingsPreserved",true)
            actualClientField.set(actualTransport,observed)
            phase="arm-real-sync-head";control("head-gate","POST")
            rule.onNodeWithText("Example").performClick();rule.editDetailAccountAndSave("bootstrap-edited","local")
            rule.awaitHomeToken("bootstrap-edited")
            waitFor(20000) {control("head-gate").getValue("prepared").jsonPrimitive.boolean}
            val head=control("head-gate");assertEquals(200,head.getValue("upstreamStatus").jsonPrimitive.int)
            assertFalse(head.getValue("timedOut").jsonPrimitive.boolean)
            report.put("headPrepared",true)
            phase="first-public-scan";val first=scan("JBSWY3DPEHPK3PXP")
            var frames:List<StackTraceElement>?=null
            waitPlain(20000) {
                frames=Thread.getAllStackTraces().values.map {it.toList()}.firstOrNull {stack->
                    stack.any {it.className=="com.xallor.profile.storage.ProfileStorage" && it.methodName=="apply"} &&
                        stack.any {it.className=="com.xallor.sync.SyncJournalStore" && it.methodName=="updateLocalIf"} &&
                        stack.any {it.className=="com.xallor.vault.EncryptedFileStore" && it.methodName=="withFileLock"}
                };frames!=null
            }
            val firstReply=synchronized(observations) {JSONObject(observations.single().toString())}
            assertEquals(200,firstReply.getInt("status"));assertTrue(firstReply.getBoolean("tls"));assertTrue(firstReply.getBoolean("network"));assertTrue(firstReply.getString("login").equals("octocat",ignoreCase=true));assertEquals("User",firstReply.getString("kind"))
            val runtime=read(coordinator,"runtime")!!
            val oldTask=rule.runOnIdle {(read(runtime,"tasks") as Map<*,*>)[first] as Job}
            assertTrue(oldTask.isActive)
            val originalUri=rule.runOnIdle {checkNotNull(model.uri(first))}
            val held=JSONObject(evidence.resolve("profile-gate-held.json").readText())
            assertTrue(held.getBoolean("held"));assertEquals(helper.getInt("pid"),held.getInt("pid"));assertEquals(Process.myUid(),held.getInt("uid"))
            val oldWriter=rule.runOnIdle {read(coordinator,"writer")!!}
            val oldVault=read(oldWriter,"vault") as com.xallor.sync.LocalVaultRepository
            val before=DeletionCutFiles.digest(context.noBackupFilesDir.resolve("vault-state/state.bin"))
            report.put("responseAt",firstReply.getLong("at")).put("applyBlockedAt",SystemClock.elapsedRealtime())
                .put("stack",JSONArray(frames!!.filter {it.className.startsWith("com.xallor.")}.map {it.className+"."+it.methodName}))
            phase="real-home-lock";device.pressHome();waitFor(10000) {model.state.value.locked}
            report.put("lockedAt",SystemClock.elapsedRealtime())
            rule.runOnIdle {
                assertTrue(model.state.value.tokens.isEmpty());assertNull(read(model,"document"));assertNull(read(coordinator,"writer"))
                assertTrue(read(oldWriter,"closed") as Boolean);assertTrue(oldTask.isCancelled)
                assertThrows(IllegalStateException::class.java) {oldVault.readLocal().close()}
                report.put("oldWriterClosed",true).put("oldTaskCancelledAtLock",true)
            }
            assertEquals(before,DeletionCutFiles.digest(context.noBackupFilesDir.resolve("vault-state/state.bin")))
            evidence.resolve("profile-gate-release.txt").createNewFile()
            waitPlain(15000) {evidence.resolve("profile-gate-exited.json").isFile && oldTask.isCompleted}
            report.put("oldTaskCompletedObservedAt",SystemClock.elapsedRealtime())
            assertEquals(before,DeletionCutFiles.digest(context.noBackupFilesDir.resolve("vault-state/state.bin")))
            report.put("cipherUnchangedAfterLateWork",true).put("oldTaskCompleted",oldTask.isCompleted)
            rule.runOnIdle {assertTrue(model.state.value.locked);assertTrue(model.state.value.tokens.isEmpty());assertNull(model.state.value.error)}
            control("head-gate","DELETE")
            phase="pin-return";launch();pin()
            waitFor(60000) {model.accounts.state.value.unlocked && model.accounts.state.value.syncStatus=="current" && !model.state.value.busy}
            inspect {doc->val d=checkNotNull(doc);assertNull(ProfileMetadata.read(d,d.entries.single {it.id==first}))}
            assertNull(model.state.value.tokens.single {it.id==first}.automaticAccount)
            rule.runOnIdle {assertTrue("The original URI must survive metadata cancellation unchanged",originalUri==model.uri(first))}
            phase="fresh-positive-scan";val second=scan("AEBAGBAFAYDQQCIKBMGA2DQPCAIREEYU")
            waitFor(60000) {model.state.value.tokens.single {it.id==second}.automaticAccount!=null}
            assertEquals(2,calls.get())
            val secondReply=synchronized(observations) {JSONObject(observations.last().toString())}
            assertEquals(200,secondReply.getInt("status"));assertTrue(secondReply.getBoolean("tls"));assertTrue(secondReply.getBoolean("network"))
            assertEquals(secondReply.getString("login"),model.state.value.tokens.single {it.id==second}.automaticAccount)
            val remoteId=secondReply.getString("remoteId")
            inspect {doc->val d=checkNotNull(doc);assertNull(ProfileMetadata.read(d,d.entries.single {it.id==first}));assertEquals(remoteId,ProfileMetadata.read(d,d.entries.single {it.id==second})!!.remoteId)}
            report.put("freshBindingVerified",true)
            phase="real-cloud-read";val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
            try {AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use {peer->
                val email=fixture.getValue("email").jsonPrimitive.content
                val parameters=peer.parameters(ParametersRequest(email)).execute()
                AccountKeys.derivePassword(parameters.scope,parameters.password,password).use {derived->
                    val session=derived.authenticationMaterial().use {it.useBytes {auth->peer.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute()}}
                    derived.unlock(peer.keys(session.accessToken,parameters.scope).execute().bundle).use {root->
                        waitFor(60000) {SyncEncryption.open(peer.syncSnapshot(session.accessToken,parameters.scope).execute(),root).use {cloud->
                            cloud.vault.entries.find {it.id==first}?.let {a->ProfileMetadata.read(cloud.vault,a)==null}==true &&
                                cloud.vault.entries.find {it.id==second}?.let {b->ProfileMetadata.read(cloud.vault,b)?.remoteId==remoteId}==true
                        }}
                    };peer.logout(session.accessToken).execute()
                }
            }} finally {password.fill('\u0000')}
            evidence.resolve("profile-lock-state.json").writeText(JSONObject().put("pid",Process.myPid()).put("first",first).put("second",second).put("remoteId",remoteId).toString(2))
            report.put("cloudSeparatedBindingsVerified",true)
            phase="actual-main-viewmodel-clear"
            // Exercise the actual lifecycle cleanup while real HTTPS sockets are pooled.
            assertTrue("Live public TLS connection must exist before testing lifecycle cleanup",baseClient.connectionPool.connectionCount()>0)
            val closeStarted=SystemClock.elapsedRealtime()
            rule.activityRule.scenario.onActivity {it.viewModelStore.clear()}
            report.put("mainClearReturnedAt",SystemClock.elapsedRealtime()).put("mainClearStartedAt",closeStarted)
            waitPlain(10000) {baseClient.dispatcher.executorService.isShutdown && baseClient.connectionPool.connectionCount()==0}
            report.put("publicPoolReleasedOffMain",true)
            passed=true;phase="complete"
        } finally {
            evidence.resolve("profile-gate-release.txt").createNewFile()
            val restored=runCatching {if(clientField!=null && oldClient!=null && transport!=null) {
                clientField.set(transport,oldClient);check(clientField.get(transport)===oldClient)
            }}.isSuccess
            report.put("passed",passed && restored).put("clientRestored",restored).put("phase",phase).put("systemPins",pins).put("publicRequests",calls.get())
            synchronized(observations) {report.put("publicResponses",JSONArray(observations))}
            DeletionCutFiles.write(evidence.resolve("profile-lock.json"),report)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class ProfileLockResumeTest : LockedUndoUi() {
    @Test fun protectedNewProcessKeepsOnlyFreshBinding() {
        val stored=JSONObject(evidence.resolve("profile-lock-state.json").readText());assertNotEquals(stored.getInt("pid"),Process.myPid())
        pin();waitForProfile()
        inspect {doc->val d=checkNotNull(doc);assertNull(ProfileMetadata.read(d,d.entries.single {it.id==stored.getString("first")}))
            assertEquals(stored.getString("remoteId"),ProfileMetadata.read(d,d.entries.single {it.id==stored.getString("second")})!!.remoteId)}
        DeletionCutFiles.write(evidence.resolve("profile-lock-resume.json"),JSONObject().put("passed",true).put("pid",Process.myPid())
            .put("previousPid",stored.getInt("pid")).put("systemPins",pins).put("contentsRecorded",false))
    }
    private fun waitForProfile()=rule.waitUntil(30000) {model.accounts.state.value.unlocked && !model.state.value.busy}
}
