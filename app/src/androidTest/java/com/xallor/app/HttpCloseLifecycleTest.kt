package com.xallor.app

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.client.AccountClient
import com.xallor.client.AccountEndpoint
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Public unauthenticated TLS to fill the real account client's pool; no account protocol claim. */
@RunWith(AndroidJUnit4::class)
class HttpCloseLifecycleTest : LockedUndoUi() {
    companion object {
        @JvmStatic @BeforeClass fun allowed() {
            check(InstrumentationRegistry.getArguments().getString("allowPublicGitHub")=="true")
            check(InstrumentationRegistry.getInstrumentation().targetContext.packageName=="com.xallor.app.debug")
        }
    }
    @Test fun realTlsAccountPoolCanCloseOnMainWithoutNetworkOnMain() {
        val report=JSONObject().put("passed",false).put("contentsRecorded",false)
        val api=AccountClient(AccountEndpoint.https("https://api.github.com"))
        val http=AccountClient::class.java.getDeclaredField("http").apply {isAccessible=true}.get(api) as OkHttpClient
        try {
            val request=Request.Builder().url("https://api.github.com/zen")
                .header("User-Agent","Xallor-Lifecycle-Test/0.1").header("X-GitHub-Api-Version","2026-03-10").build()
            assertNull(request.header("Authorization"))
            http.newCall(request).execute().use {
                assertEquals(200,it.code);assertNotNull(it.handshake);assertNotNull(it.networkResponse)
                assertTrue(it.body.string().isNotEmpty())
                report.put("realPublicTls",true)
            }
            assertTrue(http.connectionPool.connectionCount()>0)
            var failure:Throwable?=null
            val before=SystemClock.elapsedRealtime()
            rule.activityRule.scenario.onActivity {try {api.close()} catch(e:Throwable) {failure=e}}
            report.put("mainCloseBefore",before).put("mainCloseAfter",SystemClock.elapsedRealtime())
            if(failure!=null) report.put("mainFailureType",failure!!.javaClass.simpleName)
            assertNull("Actual account transport close must not perform TLS I/O on Main",failure)
            rule.waitUntil(10000) {http.dispatcher.executorService.isShutdown && http.connectionPool.connectionCount()==0}
            report.put("poolReleasedByClient",true).put("passed",true)
        } finally {
            // Test-only fallback AFTER the assertions: never count manual cleanup as client success.
            runCatching {http.dispatcher.cancelAll()};http.dispatcher.executorService.shutdown();runCatching {http.connectionPool.evictAll()}
            DeletionCutFiles.write(evidence.resolve("http-close.json"),report)
        }
    }
}
