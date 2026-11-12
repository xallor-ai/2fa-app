package com.xallor.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountKeys
import com.xallor.client.*
import com.xallor.protocol.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Installed production Android client/ART crypto -> actual CIO/SQLite. No automatic-sync UI claim. */
@RunWith(AndroidJUnit4::class)
class SyncHttpDeviceTest {
    @Test fun encryptedSnapshotCasClearAndReauthenticationOnAndroid() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val input=Json.parseToJsonElement(context.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
        val email=input.getValue("email").jsonPrimitive.content
        val password=input.getValue("password").jsonPrimitive.content.toCharArray()
        try {
            AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${input.getValue("port").jsonPrimitive.int}")).use { api ->
                val parameters=api.parameters(ParametersRequest(email)).execute()
                AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { keys ->
                    fun login()=keys.authenticationMaterial().use { auth -> auth.useBytes {
                        api.passwordLogin(PasswordLogin(email,WireBytes.encode(it)),parameters.scope).execute()
                    } }
                    val session=login(); val scope=session.account.scope
                    val bundle=api.keys(session.accessToken,scope).execute().bundle
                    keys.unlock(bundle).use { root ->
                        val proof=root.managementProof().use { it.useBytes(WireBytes::encode) }
                        val initial=api.syncHead(session.accessToken,scope).execute()
                        assertFalse(initial.enabled); assertNull(api.syncSnapshot(session.accessToken,scope).execute().ciphertext)
                        var head=api.authorizeSync(session.accessToken,SyncAuthorize(initial.version.generation,1,proof),scope).execute()
                        val plain="Android encrypted sync fixture ".repeat(2000).toByteArray()
                        val cipher=root.sealSnapshot(plain,1,1)
                        val write=SyncWrite(head.version,UUID.randomUUID().toString(),SyncPayload.encode(cipher))
                        val committed=api.writeSnapshot(session.accessToken,write,scope).execute()
                        assertEquals(committed,api.writeSnapshot(session.accessToken,write,scope).execute())
                        rejected("revision_conflict") { api.writeSnapshot(session.accessToken,write.copy(operationId=UUID.randomUUID().toString()),scope).execute() }
                        val downloaded=api.syncSnapshot(session.accessToken,scope).execute()
                        assertArrayEquals(plain,root.openSnapshot(SyncPayload.decode(downloaded.ciphertext!!),1,1))
                        val clear=SyncClear(downloaded.head.version,UUID.randomUUID().toString(),proof)
                        val removed=api.clearSync(session.accessToken,clear,scope).execute()
                        assertEquals(removed,api.clearSync(session.accessToken,clear,scope).execute())
                        assertEquals(0L,api.syncHead(session.accessToken,scope).execute().version.revision)
                        rejected("sync_reauthentication_required") { api.syncSnapshot(session.accessToken,scope).execute() }
                        rejected("sync_epoch_conflict") { api.writeSnapshot(session.accessToken,write,scope).execute() }
                        val authorize=SyncAuthorize(removed.head.version.generation,2,proof,true)
                        rejected("sync_reauthentication_required") { api.authorizeSync(session.accessToken,authorize,scope).execute() }
                        val fresh=login()
                        rejected("sync_confirmation_required") { api.authorizeSync(fresh.accessToken,authorize.copy(recreate=false),scope).execute() }
                        head=api.authorizeSync(fresh.accessToken,authorize,scope).execute()
                        val recreated=SyncWrite(head.version,UUID.randomUUID().toString(),SyncPayload.encode(root.sealSnapshot(plain,2,1)))
                        api.writeSnapshot(fresh.accessToken,recreated,scope).execute()
                        val after=api.syncSnapshot(fresh.accessToken,scope).execute()
                        assertArrayEquals(plain,root.openSnapshot(SyncPayload.decode(after.ciphertext!!),2,1))
                        api.logout(fresh.accessToken).execute()
                        rejected("invalid_credentials") { api.syncSnapshot(fresh.accessToken,scope).execute() }
                        plain.fill(0); cipher.fill(0)
                    }
                }
            }
            context.getExternalFilesDir("test-evidence")!!.apply { mkdirs() }.resolve("sync-http.json").writeText(buildJsonObject {
                put("passed",true); put("encryptedSnapshot",true); put("cas",true); put("idempotent",true)
                put("clearRejectsOldFamily",true); put("explicitRecreation",true)
            }.toString())
        } finally { password.fill('\u0000') }
    }
    private fun rejected(code: String,block: ()->Unit) {
        try { block(); fail("Expected rejected sync request") }
        catch (error: AccountClientException) { assertEquals(code,error.code) }
    }
}
