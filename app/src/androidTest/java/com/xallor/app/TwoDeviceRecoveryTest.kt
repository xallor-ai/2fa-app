package com.xallor.app

import android.view.WindowManager
import android.graphics.Rect
import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import com.xallor.otp.Base32
import com.xallor.protocol.AuthJson
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Host alternates TWO independent AVDs; only public fixtures and non-secret ID receipts cross devices. */
@RunWith(AndroidJUnit4::class)
class TwoDeviceRecoveryTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    companion object {
        lateinit var fixture: JsonObject
        lateinit var phase: String
        @JvmStatic @BeforeClass fun configure() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug")
            phase=checkNotNull(InstrumentationRegistry.getArguments().getString("phase"))
            fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
            if(phase in setOf("seed","recover","password","online-a","online-b","reset-a","reset-b","crash-seed")) {
                check(!context.noBackupFilesDir.resolve("vault-state").exists())
                check(!context.noBackupFilesDir.resolve("key-envelope.json").exists())
                context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false)
                    .putString("debug_account_origin","http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}").commit()
            }
        }
    }
    internal lateinit var model: VaultViewModel
    private val inputObservations=mutableListOf<JsonObject>()
    internal val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    internal fun waitFor(condition:()->Boolean)=rule.waitUntil(60000,condition)
    internal fun tap(text: String,scroll:Boolean=true) {
        val matcher=hasText(text) and hasClickAction()
        waitFor { rule.onAllNodes(matcher).fetchSemanticsNodes().size==1 }
        val node=rule.onNode(matcher).let { if(scroll) it.performScrollTo() else it }.assertIsEnabled()
        var previous: androidx.compose.ui.geometry.Rect?=null
        var since=android.os.SystemClock.elapsedRealtime()
        rule.waitUntil(10000) {
            val next=node.fetchSemanticsNode().boundsInWindow;val now=android.os.SystemClock.elapsedRealtime()
            if(previous!=next) { previous=next;since=now }
            now-since>=350
        }
        node.assertIsDisplayed().performClick()
    }
    internal fun field(name:String,value:String) {
        waitFor { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().size==1 }
        val field=rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed().assertIsEnabled()
        field.performClick();field.assertIsFocused()
        // Enter through the visible field and wait for the actual system keyboard.
        // Scrolling a later button before IME resize completes can invalidate its position.
        val started=SystemClock.elapsedRealtime()
        var previous:JsonObject?=null
        var stableSince=started
        rule.waitUntil(10000) {
            val current=viewport();val now=SystemClock.elapsedRealtime()
            if(previous!=current) {previous=current;stableSince=now}
            current.getValue("imeVisible").jsonPrimitive.boolean &&
                current.getValue("imeBottom").jsonPrimitive.int>0 && now-stableSince>=250
        }
        inputObservations+=buildJsonObject {
            put("field",name);put("waitMillis",SystemClock.elapsedRealtime()-started)
            put("stableMillis",SystemClock.elapsedRealtime()-stableSince);put("viewport",checkNotNull(previous))
        }
        field.performTextReplacement(value);field.assertIsFocused().assertTextContains(value)
    }
    private fun viewport():JsonObject {
        var result:JsonObject?=null
        rule.activityRule.scenario.onActivity { host ->
            val view=host.window.decorView;val insets=checkNotNull(ViewCompat.getRootWindowInsets(view))
            val frame=Rect();view.getWindowVisibleDisplayFrame(frame)
            result=buildJsonObject {
                put("imeVisible",insets.isVisible(WindowInsetsCompat.Type.ime()))
                put("imeBottom",insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
                put("width",view.width);put("height",view.height);put("visibleFrame",frame.toShortString())
            }
        }
        return checkNotNull(result)
    }
    internal fun nav(text:String) {
        tap(text,false)
        waitFor {
            if(text=="令牌") rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().size==1
            else rule.onAllNodes(hasText("分组管理") and hasClickAction()).fetchSemanticsNodes().size==1
        }
    }
    internal fun back()=rule.onNodeWithContentDescription("返回").performClick()
    internal fun loginEntry() { nav("设置");tap("登录/注册");waitFor { model.accounts.state.value.ready && !model.accounts.state.value.busy } }
    internal fun current()=waitFor { !model.accounts.state.value.busy && model.accounts.state.value.syncStatus=="current" }
    internal fun home() { back();nav("令牌") }
    internal fun add(issuer:String,name:String,secret:String) {
        rule.onNodeWithContentDescription("添加令牌").performClick();tap("手动输入")
        field("服务名称",issuer);field("账号名称",name);field("密钥",secret);tap("保存令牌")
        waitFor { !model.state.value.busy && model.state.value.tokens.any { it.account==name } && rule.onAllNodesWithContentDescription("添加令牌").fetchSemanticsNodes().isNotEmpty() }
    }
    internal fun assertTokens(names:Set<String>) {
        // After login/sync the vault document can be replaced; wait until live secrets are readable.
        waitFor {
            if(model.state.value.tokens.map { it.account }.toSet()!=names) return@waitFor false
            model.state.value.tokens.all { row ->
                val token=model.token(row.id) ?: return@all false
                try { token.secret.useBytes { it.size in 10..128 }; true }
                catch(_: IllegalStateException) { false }
            }
        }
        val expectedIds=fixture["ids"]?.jsonObject
        for(row in model.state.value.tokens) {
            expectedIds?.get(row.issuer)?.let { assertEquals(it.jsonPrimitive.content,row.id) }
            val token=checkNotNull(model.token(row.id))
            val encoded=if(row.issuer=="GitHub") "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" else "JBSWY3DPEHPK3PXP"
            val expected=Base32.decode(encoded)
            try { token.secret.useBytes { assertArrayEquals(expected,it) } } finally { expected.fill(0) }
            assertEquals(6,token.parameters.digits);assertEquals(30,token.parameters.periodSeconds)
            assertEquals(com.xallor.model.OtpAlgorithm.SHA1,token.parameters.algorithm)
        }
    }
    private fun code():String {
        val connection=URL("http://127.0.0.1:${fixture.getValue("controlPort").jsonPrimitive.int}/next-code").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=5000;connection.readTimeout=15000
            connection.setRequestProperty("Authorization","Bearer ${fixture.getValue("controlToken").jsonPrimitive.content}")
            assertEquals(200,connection.responseCode)
            val result=Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject
            assertEquals(fixture.getValue("email"),result.getValue("email"))
            return result.getValue("code").jsonPrimitive.content
        } finally { connection.disconnect() }
    }
    private fun publicScreenshotWindow(block:()->Unit) {
        check(context.packageName=="com.xallor.app.debug")
        rule.activityRule.scenario.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) };rule.waitForIdle()
        try { block() }
        finally { rule.activityRule.scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }
    private fun captureUnprotected(suffix:String) {
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertFalse("System ANR is not a successful UI state",device.hasObject(By.res("android","aerr_wait")))
        captureVisibleScreenshot(device,context.testEvidenceDirectory().resolve("two-device-$phase$suffix.png"))
        assertFalse("System ANR during screenshot",device.hasObject(By.res("android","aerr_wait")))
    }
    private fun capture(suffix:String="")=publicScreenshotWindow { captureUnprotected(suffix) }
    @Test fun actualAppPhase() {
        rule.activityRule.scenario.onActivity { model=ViewModelProvider(it)[VaultViewModel::class.java] }
        try {
            when(phase) {
                "online-a", "online-b" -> concurrentScenario()
                "reset-a", "reset-b" -> CloudResetScenario.run(this)
                "crash-seed", "crash-pending", "crash-resume" -> SyncProcessDeathScenario.run(this)
                "seed" -> {
                    add("GitHub","device-a","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
                    add("Dropbox","keep-local","JBSWY3DPEHPK3PXP")
                    loginEntry();field("邮箱",fixture.getValue("email").jsonPrimitive.content)
                    field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录");current()
                    assertTokens(setOf("device-a","keep-local"));home()
                }
                "recover" -> {
                    loginEntry();tap("验证码登录");field("邮箱",fixture.getValue("email").jsonPrimitive.content)
                    tap("获取验证码");waitFor { !model.accounts.state.value.busy && model.accounts.state.value.codeSent }
                    field("验证码",code());tap("登录")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.route=="unlock" }
                    assertNotNull(model.accounts.state.value.info);assertFalse(model.accounts.state.value.unlocked)
                    assertTrue(model.state.value.tokens.isEmpty())
                    field("密码","public wrong recovery password");tap("解锁数据")
                    waitFor { !model.accounts.state.value.busy && model.accounts.state.value.error!=null }
                    assertFalse(model.accounts.state.value.unlocked);assertTrue(model.state.value.tokens.isEmpty())
                    // Dialog inherits FLAG_SECURE when created. Only this public test fixture
                    // opens it inside the temporary screenshot scope, then closes it before restore.
                    publicScreenshotWindow {
                        tap("无法解锁？")
                        rule.onNodeWithText("邮箱登录只能验证身份。请使用密码或恢复密钥解密，也可从已解锁的旧设备或独立加密备份恢复令牌。如果这些材料都已丢失，现有令牌无法恢复；需要到原网站通过其恢复流程重新绑定双重验证。").assertExists()
                        captureUnprotected("-help")
                        tap("知道了",false)
                    }
                    assertFalse(model.accounts.state.value.unlocked);assertTrue(model.state.value.tokens.isEmpty())
                    tap("使用恢复密钥");field("恢复密钥",fixture.getValue("recovery").jsonPrimitive.content);tap("解锁数据");current()
                    assertTokens(setOf("device-a","keep-local"));home()
                    rule.onNodeWithText("GitHub").performClick();field("账号名称","device-b-edit");tap("保存更改")
                    assertTokens(setOf("device-b-edit","keep-local"));current()
                }
                "delete" -> {
                    waitFor { model.accounts.state.value.ready };current()
                    assertTokens(setOf("device-b-edit","keep-local"))
                    rule.onNodeWithText("GitHub").performClick()
                    val deletedAt=android.os.SystemClock.elapsedRealtime();tap("删除账号")
                    assertTokens(setOf("keep-local"))
                    waitFor { android.os.SystemClock.elapsedRealtime()-deletedAt>=11000 && model.accounts.state.value.syncStatus=="current" }
                    val old=fixture.getValue("previousEnvelope").jsonPrimitive.content
                    assertEquals(old,envelopeHash())
                }
                "verify" -> {
                    waitFor { model.accounts.state.value.ready };current();assertTokens(setOf("keep-local"))
                    assertEquals(fixture.getValue("previousEnvelope").jsonPrimitive.content,envelopeHash())
                }
                "password" -> {
                    loginEntry();field("邮箱",fixture.getValue("email").jsonPrimitive.content)
                    field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录");current()
                    assertTokens(setOf("keep-local"));home()
                }
                else -> error("Unknown phase")
            }
            capture()
            context.testEvidenceDirectory().resolve("two-device-$phase.json").writeText(buildJsonObject {
                put("passed",true);put("phase",phase);put("pid",android.os.Process.myPid());put("keyEnvelopeSha256",envelopeHash())
                put("ids",buildJsonObject { model.state.value.tokens.forEach { put(if(phase.startsWith("online-")) it.account else it.issuer,it.id) } })
                put("names",JsonArray(model.state.value.tokens.map { JsonPrimitive(it.account) }))
                put("syncStatus",model.accounts.state.value.syncStatus);put("applicationLock",false)
                put("inputReadiness",JsonArray(inputObservations));put("forcedKeyboardDismissal",false)
            }.toString())
        } catch(failure:Throwable) {
            context.testEvidenceDirectory().resolve("two-device-failure.json").writeText(buildJsonObject {
                val state=model.accounts.state.value
                put("phase",phase);put("route",state.route);put("busy",state.busy);put("syncStatus",state.syncStatus)
                put("error",state.error);put("count",model.state.value.tokens.size)
                put("inputReadiness",JsonArray(inputObservations));put("failure",failure.toString())
            }.toString())
            runCatching {
                context.testEvidenceDirectory().resolve("two-device-failure-viewport.json").writeText(viewport().toString())
                context.testEvidenceDirectory().resolve("two-device-failure-semantics.txt")
                    .writeText(rule.onAllNodes(isRoot(),useUnmergedTree=true).printToString())
                capture("-failure")
            }.exceptionOrNull()?.let { failure.addSuppressed(it) }
            throw failure
        }
    }
    internal fun envelopeHash()=MessageDigest.getInstance("SHA-256").digest(context.noBackupFilesDir.resolve("key-envelope.json").readBytes()).joinToString("") { "%02x".format(it) }

    internal fun metadata(token:com.xallor.model.TokenEntry)=listOf(token.issuer,token.accountLabel,token.accountAlias,
        token.groupId,token.iconId,token.parameters.algorithm.name,token.parameters.digits.toString(),token.parameters.periodSeconds.toString())
    internal fun <T> onDisk(read:(com.xallor.sync.LocalVaultRepository)->T):T {
        val opened=java.util.concurrent.CompletableFuture<ByteArray>()
        rule.runOnIdle {model.keyProtection.open(rule.activity,false) {r -> r.fold({opened.complete(it)},{opened.completeExceptionally(it)})}}
        val key=opened.get(10,java.util.concurrent.TimeUnit.SECONDS)
        try {
            val selected=com.xallor.sync.VaultLocations(context.noBackupFilesDir.toPath()).current()
            return com.xallor.sync.LocalVaultRepository(selected.directory,key).use {repository -> repository.initialize();read(repository)}
        } finally {key.fill(0)}
    }
    internal fun phaseReceipt(stage:String,requireCurrent:Boolean=false) {
        val disk=onDisk {repository -> repository.journal.status() to repository.readLocal().use {doc -> doc.entries.associate {it.id to metadata(it)}}}
        val journal=disk.first
        if(requireCurrent) assertTrue(journal.caughtUp)
        val marker=context.testEvidenceDirectory().resolve("$phase-$stage.json")
        val report=buildJsonObject {
            put("phase",phase);put("stage",stage);put("pid",android.os.Process.myPid())
            put("syncStatus",model.accounts.state.value.syncStatus);put("keyEnvelopeSha256",envelopeHash())
            put("route",model.accounts.state.value.route);put("syncEnabled",model.accounts.state.value.syncEnabled)
            put("error",model.accounts.state.value.error?.let(::JsonPrimitive) ?: JsonNull)
            put("rows",buildJsonObject {model.state.value.tokens.sortedBy {it.id}.forEach {put(it.id,it.account)}})
            put("fields",buildJsonObject {disk.second.forEach {(id,values)->put(id,JsonArray(values.map {it?.let(::JsonPrimitive) ?: JsonNull}))}})
            put("journal",buildJsonObject {
                put("scope",AuthJson.json.encodeToJsonElement(journal.scope))
                put("baseline",AuthJson.json.encodeToJsonElement(journal.baseline))
                put("caughtUp",journal.caughtUp);put("pending",journal.pendingOperation!=null)
                put("observed",AuthJson.json.encodeToJsonElement(journal.observed))
                put("resetTarget",AuthJson.json.encodeToJsonElement(journal.resetTarget))
            })
        }.toString()
        val temporary=marker.toPath().resolveSibling(marker.name+".tmp")
        temporary.toFile().writeText(report)
        java.nio.file.Files.move(temporary,marker.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /** Host coordinates transport/barriers only; both writers are real installed Compose apps. */
    private fun concurrentScenario() {
        val first=phase=="online-a"
        fun await(command:String)=rule.waitUntil(120000) {
            context.filesDir.resolve("online-command.txt").let { it.isFile && it.readText()==command }
        }
        fun receipt(stage:String)=phaseReceipt(stage,stage in setOf("seed","ready","draft","merged","final") || (!first && stage=="edited"))
        fun account() {nav("设置");tap(checkNotNull(model.accounts.state.value.info).nickname)}
        fun edit(id:String,name:String) {
            rule.onNodeWithText(model.state.value.tokens.single {it.id==id}.account).performClick()
            field("账号名称",name);tap("保存更改")
            waitFor {!model.state.value.busy && model.state.value.tokens.any {it.id==id && it.account==name}}
            rule.waitForIdle()
        }
        fun choose(text:String) {
            val before=checkNotNull(model.accounts.state.value.review)
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
            rule.onNodeWithText(text).performClick()
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.review?.revision!=before.revision}
            assertNull(model.accounts.state.value.error)
        }
        fun resolve(both:Boolean) {
            account();waitFor {model.accounts.state.value.syncStatus=="conflict"};tap("处理同步冲突")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.review!=null}
            val review=checkNotNull(model.accounts.state.value.review)
            assertEquals(1,review.fields.size);assertEquals(both,review.fields.single().allowsBoth)
            choose(if(both) "保留两份" else "本地")
            if(checkNotNull(model.accounts.state.value.review).duplicates.isNotEmpty()) choose("全部保留")
            assertTrue(checkNotNull(model.accounts.state.value.review).ready)
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("确认并同步"))
            rule.onNodeWithText("确认并同步").assertIsEnabled().performClick();current();home()
        }
        if(first) {
            add("GitHub","device-a","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            add("Dropbox","keep-local","JBSWY3DPEHPK3PXP")
        } else await("start")
        loginEntry();field("邮箱",fixture.getValue("email").jsonPrimitive.content)
        field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录");current()
        assertTokens(setOf("device-a","keep-local"));home()
        val original=model.state.value.tokens.single {it.issuer=="GitHub"}.id
        val kept=model.state.value.tokens.single {it.issuer=="Dropbox"}.id
        val envelope=envelopeHash()
        receipt(if(first) "seed" else "ready")
        await("draft")
        rule.onNodeWithText(model.state.value.tokens.single {it.id==original}.account).performClick()
        val onlineName=if(first) "online-a-edit" else "online-b-edit"
        field("账号名称",onlineName);receipt("draft")
        await("edit")
        assertTrue(model.accounts.state.value.syncEnabled)
        tap("保存更改")
        waitFor {!model.state.value.busy && model.state.value.tokens.any {it.id==original && it.account==onlineName}}
        rule.waitForIdle()
        if(!first) current() else assertNull(model.accounts.state.value.syncError)
        receipt("edited")
        if(first) {await("resolve");resolve(true)}
        else await("merged")
        waitFor {model.state.value.tokens.map {it.account}.toSet()==setOf("online-a-edit","online-b-edit","keep-local")}
        current();assertEquals(3,model.state.value.tokens.size);receipt("merged")
        val beforeDeletion=onDisk {repository -> repository.readLocal().use {doc ->
            Triple(doc.entries.filter {it.id!=original}.associate {it.id to metadata(it)},
                metadata(doc.entries.single {it.id==original}),doc.entries.map {it.id}.toSet())
        }}
        if(first) {
            await("delete")
            rule.onNodeWithText(model.state.value.tokens.single {it.id==original}.account).performClick()
            val began=SystemClock.elapsedRealtime();tap("删除账号")
            waitFor {model.state.value.tokens.none {it.id==original} && SystemClock.elapsedRealtime()-began>=11000 && model.accounts.state.value.syncStatus=="current"}
            assertEquals(2,model.state.value.tokens.size);receipt("deleted");await("finish")
        } else {
            await("offline-edit");edit(original,"offline-edit")
            waitFor {model.accounts.state.value.syncStatus=="error"}
            receipt("offline-edited");await("reconnect");resolve(false)
        }
        waitFor {model.state.value.tokens.size==3 && model.state.value.tokens.none {it.id==original} &&
            model.state.value.tokens.any {it.account=="offline-edit"} && model.accounts.state.value.syncStatus=="current"}
        assertEquals(kept,model.state.value.tokens.single {it.issuer=="Dropbox"}.id)
        assertEquals(envelope,envelopeHash());assertNull(model.codeForCopy(original))
        val newId=model.state.value.tokens.single {it.account=="offline-edit"}.id
        assertFalse(newId in beforeDeletion.third)
        val editedFields=beforeDeletion.second.toMutableList().apply {this[2]="offline-edit"}
        val expected=beforeDeletion.first+(newId to editedFields)
        val expectedNames=expected.mapValues {(_,values)->values[2] ?: values[1]}
        assertEquals(expectedNames,model.state.value.tokens.associate {it.id to it.account})
        // Independently unwrap the real device key and read the actual encrypted
        // journal to prove the original tombstone survives, not only a hidden row.
        onDisk {repository -> repository.readLocal().use { doc ->
                    assertTrue(doc.deletions.any {it.tokenId==original});assertTrue(doc.entries.none {it.id==original})
                    assertEquals(model.state.value.tokens.map {it.id}.toSet(),doc.entries.map {it.id}.toSet())
                    assertEquals(expected,doc.entries.associate {it.id to metadata(it)})
                    assertTrue(doc.groups.isEmpty());assertNull(doc.pendingUndo)
                    doc.entries.forEach {token ->
                        val expected=Base32.decode(if(token.issuer=="GitHub") "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" else "JBSWY3DPEHPK3PXP")
                        try {token.secret.useBytes {assertArrayEquals(expected,it)}} finally {expected.fill(0)}
                        assertEquals(6,token.parameters.digits);assertEquals(30,token.parameters.periodSeconds)
                        assertEquals(com.xallor.model.OtpAlgorithm.SHA1,token.parameters.algorithm)
                        assertEquals(if(token.issuer=="GitHub") "device-a" else "keep-local",token.accountLabel)
                    }
        } }
        receipt("final")
    }
}
