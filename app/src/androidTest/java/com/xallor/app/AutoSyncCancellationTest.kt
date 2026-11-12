package com.xallor.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.*
import com.xallor.app.account.AccountController
import com.xallor.client.*
import com.xallor.protocol.*
import com.xallor.sync.*
import com.xallor.vault.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Controlled delayed response boundaries, separate from real Compose automatic-sync business E2E. */
@RunWith(AndroidJUnit4::class)
class AutoSyncCancellationTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private fun main(block: ()->Unit)=instrumentation.runOnMainSync(block)
    private fun await(condition: ()->Boolean)=runBlocking { withTimeout(15000) { while(!condition()) delay(20) } }
    private fun isolated(directory: File, preferences: SharedPreferences)=object: ContextWrapper(context) {
        override fun getNoBackupFilesDir()=directory
        override fun getSharedPreferences(name: String, mode: Int)=preferences
    }
    @Test fun syncOffCancelsDelayedHeadAndPersistsDisabledBinding() = exercise(false)
    @Test fun closingControllerRejectsDelayedHeadAndKeepsLocalState() = exercise(true)

    @Test fun backgroundRefreshRetainsRunnerRootAndNextAccountActionReadsRotatedSession() {
        val fixture=Json.parseToJsonElement(context.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
        val directory=context.cacheDir.resolve("sync-refresh-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences=context.getSharedPreferences(directory.name,0)
        val endpoint=AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")
        preferences.edit().putString("debug_account_origin",endpoint.origin).commit()
        val parent=SupervisorJob()
        val controller=AccountController(isolated(directory,preferences),CoroutineScope(parent+Dispatchers.Main.immediate))
        val key=ByteArray(32) { 13 }; val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        try { AccountClient(endpoint).use { real ->
            val email=fixture.getValue("email").jsonPrimitive.content
            val parameters=real.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                val session=derived.authenticationMaterial().use { it.useBytes { auth -> real.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute() } }
                val bundle=real.keys(session.accessToken,parameters.scope).execute().bundle
                derived.unlock(bundle).use { root ->
                    LocalVaultRepository(directory.toPath(),key).use { it.initialize() }
                    AccountLocalState(endpoint.origin,session.copy(expiresAt=1),bundle).use { empty -> empty.copyOwned(root=root).use { saved ->
                        EncryptedFileStore(directory.resolve("account.bin").toPath(),key,"xallor:account-local:v1").use { it.update { AccountLocalCodec.encode(saved) } }
                    } }
                }
                main { controller.attach(key) }; await { controller.state.value.ready }
                main { controller.vaultReady({ VaultTime(1000,1000,"test") },{}) }
                await { controller.state.value.syncStatus=="current" }
                // The controller's UI snapshot predates background refresh; account work must reread disk.
                main { controller.nickname("Refresh Serialized") }
                await { !controller.state.value.busy && controller.state.value.info?.nickname=="Refresh Serialized" }
                assertNull(controller.state.value.error)
                EncryptedFileStore(directory.resolve("account.bin").toPath(),key,"xallor:account-local:v1").use { db ->
                    val bytes=db.read()!!
                    try { AccountLocalCodec.decode(bytes).use {
                        assertNotEquals(session.refreshToken,it.session!!.refreshToken)
                        assertNotNull(it.root); assertEquals("Refresh Serialized",it.session!!.account.nickname)
                    } } finally { bytes.fill(0) }
                }
            }
        } } finally {
            main { controller.close() }; runBlocking { withTimeout(15000) { parent.children.toList().joinAll() } }; parent.cancel()
            key.fill(0); password.fill('\u0000'); preferences.edit().clear().commit()
            check(directory.parentFile?.canonicalFile==context.cacheDir.canonicalFile && directory.name.startsWith("sync-refresh-")); directory.deleteRecursively()
        }
    }

    private fun exercise(close: Boolean) {
        val fixture=Json.parseToJsonElement(context.getExternalFilesDir(null)!!.resolve("account-http-input.json").readText()).jsonObject
        val directory=context.cacheDir.resolve("sync-cancel-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences=context.getSharedPreferences(directory.name,0)
        val parent=SupervisorJob()
        val controller=AccountController(isolated(directory,preferences),CoroutineScope(parent+Dispatchers.Main.immediate))
        val key=ByteArray(32) { 31 }
        val password=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        val pool=Executors.newSingleThreadExecutor()
        val release=CountDownLatch(1)
        try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use { real ->
            val email=fixture.getValue("email").jsonPrimitive.content
            val parameters=real.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
                val session=derived.authenticationMaterial().use { it.useBytes { auth -> real.passwordLogin(PasswordLogin(email,WireBytes.encode(auth)),parameters.scope).execute() } }
                val bundle=real.keys(session.accessToken,parameters.scope).execute().bundle
                derived.unlock(bundle).use { root ->
                    val head=real.syncHead(session.accessToken,parameters.scope).execute()
                    val response=AuthJson.json.encodeToString(head).toByteArray()
                    ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { listener ->
                        val origin=AccountEndpoint.loopbackForTests("http://127.0.0.1:${listener.localPort}").origin
                        check(preferences.edit().putString("debug_account_origin",origin).commit())
                        LocalVaultRepository(directory.toPath(),key).use { it.initialize() }
                        AccountLocalState(origin,session,bundle).use { empty -> empty.copyOwned(root=root).use { saved ->
                            EncryptedFileStore(directory.resolve("account.bin").toPath(),key,"xallor:account-local:v1").use { it.update { AccountLocalCodec.encode(saved) } }
                        } }
                        val received=CountDownLatch(1)
                        val server=pool.submit {
                            listener.accept().use { socket ->
                                socket.soTimeout=10000
                                val reader=socket.getInputStream().bufferedReader()
                                check(reader.readLine().startsWith("GET /v1/sync/head "))
                                while(reader.readLine().isNotEmpty()) { }
                                received.countDown(); check(release.await(15,TimeUnit.SECONDS))
                                runCatching { socket.getOutputStream().apply {
                                    write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(response); flush()
                                } }
                            }
                        }
                        main { controller.attach(key) }; await { controller.state.value.ready }
                        main { controller.vaultReady({ VaultTime(1000,1000,"test") },{}) }
                        assertTrue(received.await(15,TimeUnit.SECONDS))
                        main { if(close) controller.close() else controller.sync(false) }
                        release.countDown(); server.get(15,TimeUnit.SECONDS)
                        if(close) runBlocking { withTimeout(15000) { parent.children.toList().joinAll() } }
                        else await { controller.state.value.ready && !controller.state.value.busy && !controller.state.value.syncEnabled }
                        SyncJournalStore(directory.resolve("vault-state").toPath(),key).use { journal ->
                            assertNull(journal.status().observed); assertNull(journal.status().pendingOperation)
                            if(!close) assertFalse(journal.status().enabled)
                            journal.readLocal().use { assertTrue(it.entries.isEmpty()) }
                        }
                        if(close) { assertNull(controller.state.value.info); assertFalse(controller.state.value.ready) }
                    }
                }
                real.logout(session.accessToken).execute()
            }
        } } finally {
            release.countDown(); main { controller.close() }; runBlocking { withTimeout(15000) { parent.children.toList().joinAll() } }; parent.cancel(); pool.shutdownNow()
            key.fill(0); password.fill('\u0000'); preferences.edit().clear().commit()
            check(directory.parentFile?.canonicalFile==context.cacheDir.canonicalFile && directory.name.startsWith("sync-cancel-"))
            directory.deleteRecursively()
        }
    }
}
