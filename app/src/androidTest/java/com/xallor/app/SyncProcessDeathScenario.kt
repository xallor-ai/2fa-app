package com.xallor.app

import androidx.compose.ui.test.*
import com.xallor.protocol.AuthJson
import com.xallor.protocol.SyncWrite
import kotlinx.serialization.json.*
import org.junit.Assert.*
import java.security.MessageDigest

/** Host owns the response barrier and kills this instrumentation with the target app. */
internal object SyncProcessDeathScenario {
    fun run(test:TwoDeviceRecoveryTest)=with(test) {
        val phase=TwoDeviceRecoveryTest.phase
        val fixture=TwoDeviceRecoveryTest.fixture
        fun pendingReceipt() {
            val pending=onDisk {repository ->
                val journal=repository.journal
                checkNotNull(journal.pending(journal.acquire()))
            }
            phaseReceipt("pending")
            val bytes=AuthJson.json.encodeToString(SyncWrite.serializer(),pending).toByteArray()
            val digest=try {MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it)}} finally {bytes.fill(0)}
            val target=context.testEvidenceDirectory().resolve("$phase-upload.json").toPath()
            val temporary=target.resolveSibling(target.fileName.toString()+".tmp")
            temporary.toFile().writeText(buildJsonObject {
                put("phase",phase);put("stage","upload");put("pid",android.os.Process.myPid())
                put("operationId",pending.operationId);put("expected",AuthJson.json.encodeToJsonElement(pending.expected))
                put("requestSha256",digest)
            }.toString())
            java.nio.file.Files.move(temporary,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
        when(phase) {
            "crash-seed" -> {
                add("GitHub","before-crash","GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
                add("Dropbox","keep-local","JBSWY3DPEHPK3PXP")
                loginEntry();field("邮箱",fixture.getValue("email").jsonPrimitive.content)
                field("密码",fixture.getValue("password").jsonPrimitive.content);tap("登录");current()
                assertTokens(setOf("before-crash","keep-local"));home();phaseReceipt("seed",true)
            }
            "crash-pending" -> {
                current();assertTokens(setOf("before-crash","keep-local"))
                rule.onNodeWithText("before-crash").performClick()
                field("账号名称","after-crash");tap("保存更改")
                waitFor {!model.state.value.busy && model.state.value.tokens.any {it.account=="after-crash"}}
                waitFor {onDisk {it.journal.status().pendingOperation!=null}}
                pendingReceipt()
                // No test-success receipt for this phase: the host must force-stop us
                // before the real response is released, then require a different PID.
                rule.waitUntil(45000) {false}
            }
            "crash-resume" -> {
                current();assertTokens(setOf("after-crash","keep-local"))
                val prior=Json.parseToJsonElement(context.testEvidenceDirectory().resolve("crash-pending-pending.json").readText()).jsonObject
                assertNotEquals(prior.getValue("pid").jsonPrimitive.int,android.os.Process.myPid())
                val expected=prior.getValue("fields")
                val actual=onDisk {repository ->
                    assertTrue(repository.journal.status().caughtUp)
                    assertNull(repository.journal.status().pendingOperation)
                    repository.readLocal().use {doc ->
                        assertEquals(2,doc.entries.size);assertTrue(doc.groups.isEmpty());assertTrue(doc.deletions.isEmpty());assertNull(doc.pendingUndo)
                        buildJsonObject {doc.entries.forEach {put(it.id,JsonArray(metadata(it).map {value->value?.let(::JsonPrimitive) ?: JsonNull}))}}
                    }
                }
                assertEquals(expected,actual);phaseReceipt("final",true)
            }
            else -> error("Unknown crash phase")
        }
    }
}
