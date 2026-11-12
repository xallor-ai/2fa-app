package com.xallor.app

import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountKeys
import com.xallor.account.RecoveryKey
import com.xallor.client.AccountClient
import com.xallor.client.AccountClientException
import com.xallor.client.AccountEndpoint
import com.xallor.protocol.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CancellationException

/** Actual Android OkHttp/ART crypto to host CIO/SQLite; not a Compose login UI test. */
@RunWith(AndroidJUnit4::class)
class AccountHttpDeviceTest {
    @Test fun realPasswordRecoveryRefreshAndRevocation() {
        assertNotEquals(Looper.getMainLooper(),Looper.myLooper())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val inputFile = File(context.getExternalFilesDir(null),"account-http-input.json")
        val input = Json.parseToJsonElement(inputFile.readText()).jsonObject
        inputFile.delete()
        val port = input.getValue("port").jsonPrimitive.int
        val email = input.getValue("email").jsonPrimitive.content
        val password = input.getValue("password").jsonPrimitive.content.toCharArray()
        val recovery = input.getValue("recovery").jsonPrimitive.content.toCharArray()
        val snapshot = java.util.Base64.getUrlDecoder().decode(input.getValue("snapshot").jsonPrimitive.content)
        val started = SystemClock.elapsedRealtime()
        try {
            AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:$port")).use { api ->
                val parameters = api.parameters(ParametersRequest(email)).execute()
                AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                    val logged = derived.authenticationMaterial().use { auth -> auth.useBytes {
                        api.passwordLogin(PasswordLogin(email,WireBytes.encode(it)),parameters.scope).execute()
                    } }
                    assertEquals(email,api.account(logged.accessToken,parameters.scope).execute().email)
                    val bundle = api.keys(logged.accessToken,parameters.scope).execute()
                    derived.unlock(bundle.bundle).use { root ->
                        assertArrayEquals("Android transport interoperability".toByteArray(),root.openSnapshot(snapshot,1,1))
                    }
                    RecoveryKey.parse(recovery).use { key -> key.unlock(bundle.bundle).use { root ->
                        assertArrayEquals("Android transport interoperability".toByteArray(),root.openSnapshot(snapshot,1,1))
                        val nextPassword = "public Android changed password".toCharArray()
                        try { AccountKeys.changePassword(bundle.bundle,root,nextPassword).use { change ->
                            val changed = change.authentication.useBytes { auth -> root.managementProof().use { proof -> proof.useBytes {
                                api.changePassword(logged.accessToken,PasswordChangeRequest(bundle.revision,change.bundle,WireBytes.encode(auth),WireBytes.encode(it))).execute()
                            } } }
                            assertEquals(401,rejected { api.account(logged.accessToken,parameters.scope).execute() }.status)
                            val renamed = api.nickname(changed.accessToken,NicknameRequest("Android nickname"),parameters.scope).execute()
                            assertEquals("Android nickname",renamed.nickname)
                            val refreshed = api.refresh(RefreshRequest(changed.refreshToken),parameters.scope).execute()
                            assertEquals(renamed,api.account(refreshed.accessToken,parameters.scope).execute())
                            val cancelled = api.account(refreshed.accessToken,parameters.scope); cancelled.close()
                            try { cancelled.execute(); fail("Cancelled call returned a result") } catch (_: CancellationException) { }
                            api.logout(refreshed.accessToken).execute()
                            assertEquals(401,rejected { api.account(refreshed.accessToken,parameters.scope).execute() }.status)
                        } } finally { nextPassword.fill('\u0000') }
                    } }
                }
            }
            val output = File(context.getExternalFilesDir(null),"test-evidence").apply { mkdirs() }
            File(output,"account-http.json").writeText(buildJsonObject {
                put("passed",true); put("seconds",(SystemClock.elapsedRealtime()-started)/1000.0)
                put("scope","Android production HTTP transport and crypto against real host CIO SQLite SMTP-prepared test account; no login UI or cloud sync")
            }.toString())
        } finally { password.fill('\u0000'); recovery.fill('\u0000'); snapshot.fill(0) }
    }
    private fun rejected(block: ()->Unit): AccountClientException {
        try { block(); throw AssertionError("Expected rejected request") } catch (failure: AccountClientException) { return failure }
    }
}
