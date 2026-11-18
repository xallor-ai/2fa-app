package com.xallor.app

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.xallor.app.security.DeviceVaultKey
import com.xallor.model.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.*
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.*

/** Debug/emulator characterization, not release benchmark certification. All 1000
 * entries are read through the real encrypted journal and production ViewModel. */
@RunWith(AndroidJUnit4::class)
class LargeVaultPerformanceTest {
    @get:Rule val rule=createEmptyComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val report=JSONObject().put("passed",false).put("tokenCount",1000)
        .put("releaseBenchmark",false).put("physicalDevice",false).put("appLock",false)
    private var scenario:ActivityScenario<MainActivity>?=null
    private var current:MainActivity?=null
    private fun model()=ViewModelProvider(checkNotNull(current))[VaultViewModel::class.java]
    private fun now()=SystemClock.elapsedRealtimeNanos()
    private fun ms(start:Long)=(now()-start)/1_000_000.0
    private fun waitFor(test:()->Boolean)=rule.waitUntil(30000,test)
    private fun account(text:String)=rule.onNode(hasText(text) and !hasSetTextAction(),useUnmergedTree=true)
    private fun capture(name:String) {
        rule.waitForIdle()
        scenario!!.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try {captureVisibleScreenshot(UiDevice.getInstance(instrumentation),context.testEvidenceDirectory().resolve("large-vault-$name.png"))}
        finally {scenario!!.onActivity {it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)}}
    }
    private fun sample(values:List<Double>):JSONObject {
        val sorted=values.sorted()
        fun percentile(p:Double)=if(sorted.isEmpty()) JSONObject.NULL else sorted[(kotlin.math.ceil(sorted.size*p).toInt()-1).coerceAtLeast(0)]
        return JSONObject().put("count",sorted.size).put("p50Millis",percentile(.5)).put("p95Millis",percentile(.95))
            .put("maxMillis",sorted.lastOrNull()?:JSONObject.NULL).put("samplesMillis",JSONArray(values))
    }

    @Test fun encryptedThousandTokenHomeSearchScrollAndRefresh() {
        BackupFlowTest.resetDedicatedDebugFixture()
        val frames=Collections.synchronizedList(mutableListOf<Double>())
        val late=Collections.synchronizedList(mutableListOf<Double>())
        val frameThread=HandlerThread("public-perf-frames").apply {start()}
        val droppedFrameReports=AtomicInteger()
        var observedWindow:Window?=null
        val listener=Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            droppedFrameReports.addAndGet(dropped)
            frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION)/1_000_000.0)
        }
        val handler=Handler(Looper.getMainLooper())
        var due=0L
        val heartbeat=object:Runnable {
            override fun run() {
                val time=SystemClock.uptimeMillis()
                if(due>0) late.add((time-due).coerceAtLeast(0).toDouble())
                due=time+20;handler.postAtTime(this,due)
            }
        }
        try {
            var key:ByteArray?=null
            ActivityScenario.launch(MainActivity::class.java).use { setup ->
                setup.onActivity { DeviceVaultKey(it).open(it,false) {result->key=result.getOrThrow()} }
            }
            val dataKey=checkNotNull(key)
            try {
                val work=UUID(1,1).toString()
                val started=now()
                LocalVaultRepository(context.noBackupFilesDir.toPath(),dataKey).use { repo ->
                    repo.initialize()
                    repo.updateLocal {
                        VaultDocument((0 until 1000).map {n->TokenEntry(
                            listOf("GitHub","Dropbox","Notion","Proton")[n%4],"perf-%04d@example.com".format(n),
                            SecretBytes(MessageDigest.getInstance("SHA-256").digest("xallor-public-perf-$n".toByteArray()).copyOf(20)),
                            OtpParameters(OtpAlgorithm.entries[n%3],if(n%2==0)6 else 8,listOf(30,45,60)[n%3]),
                            UUID(0,n+1L).toString(),groupId=if(n%2==0)work else null)
                        },listOf(TokenGroup(work,"Performance work")))
                    }
                }
                report.put("fixtureWriteMillis",ms(started))
                val reads=mutableListOf<Double>()
                repeat(3) {
                    val start=now()
                    LocalVaultRepository(context.noBackupFilesDir.toPath(),dataKey).use {repo->
                        repo.initialize();repo.readLocal().use {doc->assertEquals(1000,doc.entries.size);assertEquals(1000,doc.entries.map {it.id}.toSet().size)}
                    }
                    reads+=ms(start)
                }
                report.put("encryptedReopen",sample(reads))
                LocalVaultRepository(context.noBackupFilesDir.toPath(),dataKey).use {repo->
                    repo.initialize();repo.readLocal().use {doc->
                        report.put("isolatedComputations",measureVaultComputations(instrumentation,doc))
                        report.put("backgroundProjection",measureBackgroundProjection(doc))
                    }
                }
            } finally {dataKey.fill(0)}

            val start=now()
            scenario=ActivityScenario.launch(MainActivity::class.java)
            scenario!!.onActivity {current=it}
            waitFor {!model().state.value.locked && model().state.value.tokens.size==1000}
            account("perf-0000@example.com").assertIsDisplayed()
            report.put("warmProcessActivityToVisibleMillis",ms(start))
            scenario!!.onActivity {
                observedWindow=it.window;it.window.addOnFrameMetricsAvailableListener(listener,Handler(frameThread.looper))
                handler.post(heartbeat)
            }
            capture("home")
            val searchTimes=mutableListOf<Double>()
            val queries=listOf("PERF-0999@EXAMPLE.COM","perf-0500@example.com","gitlhub","nothing-matches-zzzz")
            repeat(3) {
                queries.forEach {query->
                    val began=now()
                    rule.onNodeWithContentDescription("搜索账号").performTextReplacement(query)
                    when(query) {
                        "PERF-0999@EXAMPLE.COM" -> account("perf-0999@example.com").assertIsDisplayed()
                        "perf-0500@example.com" -> account("perf-0500@example.com").assertIsDisplayed()
                        "gitlhub" -> {rule.onNodeWithText("含近似匹配").assertIsDisplayed();account("perf-0000@example.com").assertIsDisplayed()}
                        else -> rule.onNodeWithText("没有匹配的令牌").assertIsDisplayed()
                    }
                    searchTimes+=ms(began)
                }
            }
            report.put("queryActionToVerifiedResult",sample(searchTimes)).put("queryOrder",JSONArray(queries))
            rule.onNodeWithContentDescription("搜索账号").performTextReplacement("")
            UiDevice.getInstance(instrumentation).pressBack()
            rule.waitForIdle()
            val searchBounds=rule.onNodeWithContentDescription("搜索账号").fetchSemanticsNode().boundsInWindow
            val jumps=mutableListOf<Double>()
            for(index in listOf(999,500,0,990,250,750,0)) {
                val began=now()
                rule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
                account("perf-%04d@example.com".format(index)).assertIsDisplayed()
                jumps+=ms(began)
                assertEquals(searchBounds,rule.onNodeWithContentDescription("搜索账号").fetchSemanticsNode().boundsInWindow)
            }
            report.put("scrollIndexActionToVerifiedRow",sample(jumps))
            repeat(10) {rule.onNode(hasScrollToIndexAction()).performTouchInput {swipeUp(durationMillis=300)} }
            capture("scrolled")
            rule.onNode(hasText("Performance work") and hasClickAction()).performClick()
            account("perf-0000@example.com").assertIsDisplayed()
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(200)
            rule.onNode(hasText("未分组") and hasClickAction()).performClick()
            account("perf-0001@example.com").assertIsDisplayed()
            rule.onNode(hasText("全部") and hasClickAction()).performClick()
            account("perf-0000@example.com").assertIsDisplayed()
            report.put("groupChangeStartsAtFirstResult",true)
            // Call the real suspend refresh: admission is only work before the
            // first suspension; completion includes worker/dispatcher latency.
            // Neither metric includes subsequent Compose rendering.
            val method=VaultViewModel::class.java.getDeclaredMethod("publish",Continuation::class.java).apply {isAccessible=true}
            suspend fun refreshModel(): Boolean = suspendCoroutineUninterceptedOrReturn { continuation ->
                method.invoke(model(), continuation)
            }
            val refresh=mutableListOf<Double>()
            val completion=mutableListOf<Double>()
            runBlocking {
                repeat(30) {
                    withContext(Dispatchers.Main.immediate) {
                        val began=now()
                        val pending=async(start=CoroutineStart.UNDISPATCHED) {refreshModel()}
                        refresh+=ms(began)
                        assertTrue(pending.await());completion+=ms(began)
                    }
                    rule.waitForIdle()
                }
            }
            report.put("forcedRefreshAdmission",sample(refresh)).put("forcedRefreshCompletion",sample(completion))
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(750)
            val beforeTickBounds=account("perf-0750@example.com").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val initial=model().state.value.tokens.map {it.code}
            val frameOffset=frames.size
            val lateOffset=late.size
            val idleStart=now()
            // The Compose test clock advances when synchronized. Sleeping alone leaves
            // recompositions queued, even though the real ViewModel timer still runs.
            // Drain actual UI work throughout this window; never change wall-clock time.
            while(ms(idleStart)<32000) {SystemClock.sleep(100);rule.waitForIdle()}
            rule.waitForIdle()
            val afterTicks=model().state.value.tokens
            assertEquals(1000,afterTicks.size)
            assertTrue("30-second tokens must rotate in real elapsed time",afterTicks.withIndex().any {(i,row)->i%3==0 && row.code!=initial[i]})
            assertEquals(beforeTickBounds,account("perf-0750@example.com").assertIsDisplayed().fetchSemanticsNode().boundsInWindow)
            report.put("naturalTicksPreserveScroll",true)
            report.put("naturalTickObservationMillis",ms(idleStart))
                .put("naturalTickFrameDurations",sample(synchronized(frames){frames.drop(frameOffset)}))
                .put("naturalTickHandlerLateness",sample(synchronized(late){late.drop(lateOffset)}))
            assertTrue("A 32-second render window must observe ongoing countdown frames",frames.size-frameOffset>=20)
            capture("after-ticks")
            report.put("passed",true)
        } catch(error:Throwable) {
            report.put("failure",error.toString())
            runCatching {context.testEvidenceDirectory().resolve("large-vault-failure.txt").writeText(rule.onRoot(useUnmergedTree=true).printToString())}
            runCatching {capture("failure")}
            throw error
        } finally {
            instrumentation.runOnMainSync {handler.removeCallbacks(heartbeat);observedWindow?.removeOnFrameMetricsAvailableListener(listener)}
            frameThread.quitSafely();frameThread.join(5000)
            report.put("renderedFrameTotalDuration",sample(synchronized(frames){frames.toList()}))
                .put("mainHandlerLateness20ms",sample(synchronized(late){late.toList()}))
                .put("droppedFrameReports",droppedFrameReports.get())
                .put("pid",android.os.Process.myPid())
            context.testEvidenceDirectory().resolve("large-vault.json").writeText(report.toString(2))
            scenario?.close()
        }
    }
}
