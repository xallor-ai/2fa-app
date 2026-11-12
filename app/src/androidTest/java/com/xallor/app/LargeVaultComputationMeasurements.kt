package com.xallor.app

import android.app.Instrumentation
import android.os.Looper
import android.os.SystemClock
import com.xallor.model.TokenSearch
import com.xallor.otp.Totp
import com.xallor.vault.VaultDocument
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

/** Actual ART/main-thread production computations, separate from rendering and IO.
 * Explicit epoch arguments exercise boundaries without changing the device clock.
 * The decorator counts calls but delegates every OTP to the real implementation. */
internal fun measureVaultComputations(instrumentation:Instrumentation,document:VaultDocument):JSONObject {
    assertEquals(1000,document.entries.size)
    val report=JSONObject().put("passed",false).put("controlledEpochArguments",true)
        .put("deviceClockChanged",false).put("thread","Android main")
    fun samples(values:List<Double>):JSONObject {
        val sorted=values.sorted()
        fun p(value:Double)=sorted[(kotlin.math.ceil(sorted.size*value).toInt()-1).coerceAtLeast(0)]
        return JSONObject().put("count",values.size).put("p50Millis",p(.5)).put("p95Millis",p(.95))
            .put("maxMillis",sorted.last()).put("samplesMillis",JSONArray(values))
    }
    fun elapsed(action:()->Unit):Double {
        check(Looper.myLooper()==Looper.getMainLooper())
        val start=SystemClock.elapsedRealtimeNanos();action()
        return (SystemClock.elapsedRealtimeNanos()-start)/1_000_000.0
    }
    var computations=0
    val cache=TokenRowCache {entry,time->computations++;Totp.generate(entry.secret,entry.parameters,time)}
    var rows=emptyList<TokenRow>()
    val fresh=mutableListOf<Double>();val hits=mutableListOf<Double>();val rollover=mutableListOf<Double>()
    val actualCalls=JSONArray()
    try {
        repeat(10) {index->
            val boundary=180L*(index+1) // LCM of the fixture's 30/45/60-second periods.
            instrumentation.runOnMainSync {
                cache.clear();computations=0
                fresh+=elapsed {rows=cache.render(document,boundary-1)}
                assertEquals(1000,computations)
                computations=0
                rollover+=elapsed {rows=cache.render(document,boundary)}
                assertEquals(1000,computations)
                actualCalls.put(JSONObject().put("epochSeconds",boundary).put("fresh",1000).put("rollover",computations))
                // Check all generated outputs, outside the timed calculation.
                document.entries.zip(rows).forEach {(entry,row)->
                    assertEquals(Totp.generate(entry.secret,entry.parameters,boundary),row.code)
                    assertEquals(entry.parameters.periodSeconds,row.remaining)
                }
                repeat(3) {
                    computations=0
                    hits+=elapsed {rows=cache.render(document,boundary+1)}
                    assertEquals(0,computations)
                    assertTrue(rows.all {it.remaining==it.period-1})
                }
            }
        }
        report.put("firstSnapshot",samples(fresh)).put("allCountersChanged",samples(rollover))
            .put("sameCounters",samples(hits)).put("otpCallCounts",actualCalls)
        val queries=listOf("PERF-0999@EXAMPLE.COM","gitlhub","github perf-0","nothing-matches-zzzz","","工作")
        val results=JSONArray()
        for(query in queries) {
            val times=mutableListOf<Double>()
            var ranked=emptyList<Pair<String,Int>>()
            repeat(10) {
                instrumentation.runOnMainSync {
                    times+=elapsed {
                        val search=TokenSearch(query)
                        ranked=rows.mapNotNull {row->search.rank(row.issuer,row.originalAccount,row.account,row.automaticAccount)?.let {row.id to it}}.sortedBy {it.second}
                    }
                }
                when(query) {
                    "PERF-0999@EXAMPLE.COM" -> {assertEquals(1,ranked.size);assertEquals(document.entries[999].id,ranked.single().first);assertEquals(0,ranked.single().second)}
                    "gitlhub" -> {assertEquals(250,ranked.size);assertTrue(ranked.all {it.second==2})}
                    "github perf-0" -> {assertEquals(250,ranked.size);assertTrue(ranked.all {it.second==1})}
                    "" -> assertEquals(1000,ranked.size)
                    else -> assertTrue(ranked.isEmpty())
                }
            }
            results.put(JSONObject().put("query",query).put("resultCount",ranked.size).put("timing",samples(times)))
        }
        report.put("searchAndStableSort",results).put("passed",true)
    } finally {cache.clear()}
    return report
}

/** Exercise the same asynchronous projector used by VaultViewModel. Both the
 * caller and result application run on Android main; every real HMAC must run
 * elsewhere. Explicit epochs test a full 1000-token rollover, not just hits. */
internal fun measureBackgroundProjection(document: VaultDocument): JSONObject = runBlocking {
    val epoch = AtomicLong(179)
    val calls = AtomicInteger()
    val renderer = TokenRowProjection(epochSeconds = epoch::get, cacheFactory = {
        TokenRowCache { token, time ->
            check(Looper.myLooper() != Looper.getMainLooper()) { "HMAC ran on Android main" }
            calls.incrementAndGet()
            Totp.generate(token.secret, token.parameters, time)
        }
    })
    val results = JSONArray()
    try {
        withContext(Dispatchers.Main.immediate) {
            repeat(10) { iteration ->
                val boundary = 180L * (iteration + 1)
                renderer.clear()
                for ((kind, time, expected) in listOf(Triple("firstSnapshot", boundary - 1, 1000),
                    Triple("allCountersChanged", boundary, 1000), Triple("sameCounters", boundary + 1, 0))) {
                    epoch.set(time); calls.set(0)
                    val began = SystemClock.elapsedRealtimeNanos()
                    val pending = async(start = CoroutineStart.UNDISPATCHED) { renderer.render(document) }
                    val admission = (SystemClock.elapsedRealtimeNanos() - began) / 1_000_000.0
                    val rows = checkNotNull(pending.await())
                    val total = (SystemClock.elapsedRealtimeNanos() - began) / 1_000_000.0
                    check(Looper.myLooper() == Looper.getMainLooper())
                    assertEquals(expected, calls.get()); assertEquals(1000, rows.size)
                    // Independent real OTP output check off main and outside timing.
                    withContext(Dispatchers.Default) {
                        document.entries.zip(rows).forEach { (token, row) ->
                            assertEquals(Totp.generate(token.secret, token.parameters, time), row.code)
                            assertEquals(Totp.remainingSeconds(token.parameters.periodSeconds, time), row.remaining)
                        }
                    }
                    results.put(JSONObject().put("kind", kind).put("epochSeconds", time)
                        .put("otpCalls", expected).put("ownerAdmissionMillis", admission).put("completionMillis", total))
                }
            }
        }
    } finally { withContext(Dispatchers.Main.immediate) { renderer.clear() } }
    JSONObject().put("passed", true).put("allRealHmacOffMain", true).put("callerAndResumeOnMain", true)
        .put("deviceClockChanged", false).put("samples", results)
}
