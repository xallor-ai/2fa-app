package com.xallor.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.account.AccountController
import com.xallor.account.AccountLocalCodec
import com.xallor.account.AccountLocalState
import com.xallor.client.AccountClient
import com.xallor.client.AccountEndpoint
import com.xallor.protocol.*
import com.xallor.vault.EncryptedFileStore
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Lifecycle boundary tests, separate from the real registration/login UI E2E. */
@RunWith(AndroidJUnit4::class)
class AccountControllerLifecycleTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private fun main(block: ()->Unit)=instrumentation.runOnMainSync(block)
    private fun await(condition: ()->Boolean)=runBlocking { withTimeout(15_000) { while(!condition()) delay(20) } }
    private fun isolated(directory: File, preferences: SharedPreferences)=object: ContextWrapper(context) {
        override fun getNoBackupFilesDir()=directory
        override fun getSharedPreferences(name: String,mode: Int)=preferences
    }

    @Test fun closingDuringNetworkReadDiscardsLateResponseAndWipesInput() {
        val fixture=Json.parseToJsonElement(context.filesDir.resolve("account-http-input.json").readText()).jsonObject
        val email=fixture.getValue("email").jsonPrimitive.content
        val parameters=AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getValue("port").jsonPrimitive.int}")).use {
            it.parameters(ParametersRequest(email)).execute()
        }
        val response=AuthJson.json.encodeToString(parameters).toByteArray()
        val directory=context.cacheDir.resolve("account-lifecycle-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences=context.getSharedPreferences(directory.name,Context.MODE_PRIVATE)
        val parent=SupervisorJob(); val scope=CoroutineScope(parent+Dispatchers.Main.immediate)
        val key=ByteArray(32) { 42 }; val input=fixture.getValue("password").jsonPrimitive.content.toCharArray()
        val received=CountDownLatch(1); val release=CountDownLatch(1)
        val pool=Executors.newSingleThreadExecutor()
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { socket ->
            preferences.edit().putString("debug_account_origin","http://127.0.0.1:${socket.localPort}").commit()
            val controller=AccountController(isolated(directory,preferences),scope)
            val server=pool.submit {
                socket.accept().use { peer ->
                    peer.soTimeout=10_000
                    val reader=peer.getInputStream().bufferedReader()
                    assertTrue(reader.readLine().startsWith("POST /v1/auth/parameters "))
                    var length=0
                    while(true) { val line=reader.readLine(); if(line.isEmpty()) break
                        if(line.startsWith("Content-Length:",true)) length=line.substringAfter(':').trim().toInt() }
                    repeat(length) { check(reader.read()!=-1) }
                    received.countDown(); check(release.await(15,TimeUnit.SECONDS))
                    // Deliberately delayed transport response; payload came from the actual backend above.
                    runCatching { peer.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(response); flush()
                    } }
                }
            }
            try {
                main { controller.attach(key) }; await { controller.state.value.ready }
                main { controller.loginPassword(email,input) }
                assertTrue(received.await(15,TimeUnit.SECONDS))
                val jobs=parent.children.toList()
                main { controller.close() }
                release.countDown(); server.get(15,TimeUnit.SECONDS)
                runBlocking { withTimeout(15_000) { jobs.joinAll() } }
                assertTrue(input.all { it=='\u0000' }); assertNull(controller.state.value.info)
                assertFalse(controller.state.value.ready); assertFalse(directory.resolve("account.bin").exists())
                main { controller.attach(key) }; await { controller.state.value.ready }
                assertNull(controller.state.value.info); assertFalse(controller.state.value.unlocked)
            } finally {
                release.countDown(); main { controller.close() }; parent.cancel(); pool.shutdownNow()
                preferences.edit().clear().commit(); input.fill('\u0000'); key.fill(0); directory.deleteRecursively()
            }
        }
    }

    @Test fun unreadableCredentialFileDisablesWritesAndPreservesCiphertext() {
        val directory=context.cacheDir.resolve("account-corrupt-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences=context.getSharedPreferences(directory.name,Context.MODE_PRIVATE)
        val parent=SupervisorJob(); val controller=AccountController(isolated(directory,preferences),CoroutineScope(parent+Dispatchers.Main.immediate))
        val key=ByteArray(32) { 21 }; val file=directory.resolve("account.bin")
        try {
            EncryptedFileStore(file.toPath(),key,"xallor:account-local:v1").use { store ->
                AccountLocalState().use { state -> store.update { AccountLocalCodec.encode(state) } }
            }
            main { controller.attach(key) }; await { controller.state.value.ready }
            val damaged=file.readBytes().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
            file.writeBytes(damaged)
            main { controller.sync(false) }; await { !controller.state.value.busy }
            assertFalse(controller.state.value.ready); assertNull(controller.state.value.info)
            assertNotNull(controller.state.value.error); assertArrayEquals(damaged,file.readBytes())
            val input="public cancelled password".toCharArray()
            main { controller.loginPassword("test@example.test",input) }
            assertTrue(input.all { it=='\u0000' }); assertArrayEquals(damaged,file.readBytes())
            main { controller.cancel() }; await { !controller.state.value.busy }
            assertFalse(controller.state.value.ready); assertArrayEquals(damaged,file.readBytes())
        } finally { main { controller.close() }; parent.cancel(); key.fill(0); preferences.edit().clear().commit(); directory.deleteRecursively() }
    }
}
