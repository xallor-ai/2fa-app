package com.xallor.app

import android.os.SystemClock
import androidx.compose.ui.test.*
import com.xallor.otp.Base32
import com.xallor.protocol.AuthJson
import kotlinx.serialization.json.*
import org.junit.Assert.*

/** Two real UI actors. The host observes SQLite and coordinates their connection,
 * but performs no snapshot/authorization/clear mutation on either actor's behalf. */
internal object CloudResetScenario {
    fun run(host:TwoDeviceRecoveryTest) { with(host) {
        val first=TwoDeviceRecoveryTest.phase=="reset-a"
        val fixture=TwoDeviceRecoveryTest.fixture
        fun await(command:String)=rule.waitUntil(120000) {
            context.filesDir.resolve("online-command.txt").let {it.isFile && it.readText()==command}
        }
        fun account() {nav("设置");tap(checkNotNull(model.accounts.state.value.info).nickname)}
        fun preview() {
            tap("恢复同步")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.resetPreview!=null}
            assertEquals("syncReset",model.accounts.state.value.route)
        }
        fun rejectOldSession() {
            preview();tap("确认恢复同步")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.error!=null}
            assertEquals("请重新验证身份后继续",model.accounts.state.value.error)
            assertEquals("syncReset",model.accounts.state.value.route)
            assertNotNull(onDisk {it.journal.status().resetTarget})
        }
        fun reauthenticateOnly() {
            tap("重新验证身份");field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.route=="account" && model.accounts.state.value.syncStatus=="reset"}
            val status=onDisk {it.journal.status()}
            assertNotNull(status.resetTarget);assertFalse(status.caughtUp)
        }
        fun readFields()=onDisk {repository -> repository.readLocal().use {doc -> doc.entries.associate {it.id to metadata(it)}}}
        fun verify(expected:Map<String,List<String?>>) {
            waitFor {model.state.value.tokens.associate {it.id to it.account}==expected.mapValues {(_,fields)->fields[2] ?: fields[1]}}
            onDisk {repository -> repository.readLocal().use {doc ->
                assertEquals(expected,doc.entries.associate {it.id to metadata(it)})
                assertTrue(doc.groups.isEmpty());assertTrue(doc.deletions.isEmpty());assertNull(doc.pendingUndo)
                doc.entries.forEach {token ->
                    val bytes=Base32.decode(if(token.issuer=="GitHub") "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" else "JBSWY3DPEHPK3PXP")
                    try {token.secret.useBytes {assertArrayEquals(bytes,it)}} finally {bytes.fill(0)}
                }
            }}
        }
        if(first) {
            add("GitHub","device-a","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            add("Dropbox","keep-local","JBSWY3DPEHPK3PXP")
        } else await("start")
        loginEntry();field("邮箱",fixture.getValue("email").jsonPrimitive.content)
        field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录");current();home()
        assertTokens(setOf("device-a","keep-local"))
        val initial=readFields();assertEquals(2,initial.size)
        val original=model.state.value.tokens.single {it.issuer=="GitHub"}.id
        val changed=initial+(original to initial.getValue(original).toMutableList().apply {this[2]="stale-b-edit"})
        val envelope=envelopeHash()
        phaseReceipt(if(first) "seed" else "ready",true)
        if(first) {
            await("clear");account();tap("云端副本")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.cloudLoaded}
            assertEquals(2,model.accounts.state.value.cloud.size)
            tap("清空云端副本")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.cloud.isEmpty()}
            verify(initial);phaseReceipt("cleared")
            await("verify-stale");back()
            waitFor {model.accounts.state.value.syncStatus in setOf("reset","reauth")}
            rejectOldSession();verify(initial);phaseReceipt("old-denied")
            await("reauth");reauthenticateOnly();verify(initial);phaseReceipt("reauth-only")
            await("rebuild");preview();tap("确认恢复同步")
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.syncStatus=="conflict"}
            tap("处理同步冲突");waitFor {!model.accounts.state.value.busy && model.accounts.state.value.review!=null}
            val before=checkNotNull(model.accounts.state.value.review);assertEquals(1,before.fields.size)
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("云端"))
            rule.onNodeWithText("云端").performClick()
            waitFor {!model.accounts.state.value.busy && model.accounts.state.value.review?.revision!=before.revision}
            assertNull(model.accounts.state.value.error);assertTrue(checkNotNull(model.accounts.state.value.review).ready)
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("确认并同步"))
            rule.onNodeWithText("确认并同步").assertIsEnabled().performClick();current();home()
        } else {
            await("offline-edit")
            rule.onNodeWithText("device-a").performClick();field("账号名称","stale-b-edit");tap("保存更改")
            waitFor {!model.state.value.busy && model.accounts.state.value.syncStatus=="error"}
            verify(changed);phaseReceipt("offline")
            await("reconnect");waitFor {model.accounts.state.value.syncStatus in setOf("reset","reauth")}
            account();rejectOldSession();verify(changed);phaseReceipt("old-denied")
            await("reauth");reauthenticateOnly();verify(changed);phaseReceipt("reauth-only")
            await("rebuild");preview();tap("确认恢复同步");current();home()
            verify(changed);phaseReceipt("rebuilt",true)
            await("finish")
            val expected=Json.parseToJsonElement(context.filesDir.resolve("cloud-reset-target.json").readText())
            var next=0L;var caught=false
            waitFor {
                val now=SystemClock.elapsedRealtime()
                if(now>=next) {
                    caught=onDisk {AuthJson.json.encodeToJsonElement(it.journal.status().baseline)==expected}
                    next=now+500
                }
                caught && model.accounts.state.value.syncStatus=="current"
            }
        }
        verify(changed);assertEquals(envelope,envelopeHash());phaseReceipt("final",true)
    } }
}
