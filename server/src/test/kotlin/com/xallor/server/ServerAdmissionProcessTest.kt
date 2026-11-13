package com.xallor.server

import com.xallor.protocol.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

/** Fixed local bursts against the real installed server; not a public load/SLO claim. */
class ServerAdmissionProcessTest {
    @TempDir lateinit var directory:Path
    private fun report(name:String, value:JsonObject) {
        val path=Path.of("build/reports/admission-pressure/$name.json")
        Files.createDirectories(path.parent);Files.writeString(path,value.toString())
    }
    private fun setup():Pair<Path,Path> {
        val secret=directory.resolve("public.secret");Files.write(secret,ByteArray(32) {(it+29).toByte()})
        return directory.resolve("pressure.db") to secret
    }
    private fun burst(count:Int, action:()->HttpResponse<String>):List<HttpResponse<String>> {
        val pool=Executors.newFixedThreadPool(count);val start=CountDownLatch(1)
        return try {
            val calls=(1..count).map {pool.submit<HttpResponse<String>> {start.await();action()} }
            start.countDown();calls.map {it.get(30,TimeUnit.SECONDS)}
        } finally {pool.shutdownNow();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS))}
    }
    private fun failure(response:HttpResponse<String>, status:Int, code:String) {
        assertEquals(status,response.statusCode());assertEquals(code,AuthJson.json.decodeFromString<ApiFailure>(response.body()).error)
        assertEquals("no-store",response.headers().firstValue("cache-control").orElse(""))
        if(status==429) assertTrue(response.headers().firstValue("retry-after").orElse("").toLong()>0)
    }

    @Test fun `48 real password requests cannot overshoot the durable email budget or revoke another session`() {
        val (database,secret)=setup()
        SmtpInbox().use { inbox ->
            var oldPid=0L
            var retained:TestAccount?=null
            try {
                DistributionServerProcess(database,secret,inbox.port).use { main ->
                    oldPid=main.process.pid();val api=main.ready()
                    val user=register(api,inbox,"burst-a@example.test");retained=user
                    val wrong=PasswordLogin(user.email,WireBytes.encode(ByteArray(32) {7}))
                    val started=System.nanoTime();val replies=burst(48) {api.json("POST","/v1/auth/password",wrong)}
                    val statuses=replies.groupingBy {it.statusCode()}.eachCount()
                    assertEquals(38,statuses[429]);assertEquals(10,(statuses[401]?:0)+(statuses[503]?:0))
                    replies.forEach { when(it.statusCode()) {
                        429->failure(it,429,"rate_limited")
                        401->failure(it,401,"invalid_credentials")
                        503->failure(it,503,"busy")
                        else->fail("Unexpected status from bounded password pressure")
                    } }
                    assertEquals(user.session.account,AuthJson.json.decodeFromString<AccountInfo>(api.raw("GET","/v1/account",token=user.session.accessToken).ok()))
                    register(api,inbox,"burst-b@example.test").use { other ->
                        val request=other.enrollment.authentication.useBytes {PasswordLogin(other.email,WireBytes.encode(it))}
                        val session=AuthJson.json.decodeFromString<SessionReply>(api.json("POST","/v1/auth/password",request).ok())
                        val bundle=AuthJson.json.decodeFromString<KeyBundleReply>(api.raw("GET","/v1/account/keys?accountId=${user.session.account.scope.accountId}",token=session.accessToken).ok())
                        assertEquals(other.enrollment.bundle,bundle.bundle)
                    }
                    report("password-burst",buildJsonObject {
                        put("passed",true);put("requests",48);put("rateLimited",38);put("unauthorized",statuses[401]?:0)
                        put("busy",statuses[503]?:0);put("elapsedMillis",(System.nanoTime()-started)/1000000)
                        put("sessionIsolationVerified",true);put("serverPid",oldPid)
                    })
                }
                val user=checkNotNull(retained)
                val key=ServerSecrets(ByteArray(32) {(it+29).toByte()}).use {WireBytes.encode(it.keyed("limit:password-email:${user.email}"))}
                val started=DriverManager.getConnection("jdbc:sqlite:$database").use { db ->
                    val row=checkNotNull(db.one("SELECT started_at,count FROM rate_limits WHERE bucket=?",key) {it.getLong(1) to it.getInt(2)})
                    assertEquals(10,row.second);row.first
                }
                DistributionServerProcess(database,secret,inbox.port).use { restarted ->
                    assertNotEquals(oldPid,restarted.process.pid());val api=restarted.ready()
                    val now=System.currentTimeMillis()
                    assertTrue(now>=started && now<started+60000,"Restart must stay inside the original rate window without a backward-clock substitute")
                    failure(api.json("POST","/v1/auth/password",PasswordLogin(user.email,WireBytes.encode(ByteArray(32) {7}))),429,"rate_limited")
                    api.raw("GET","/v1/account",token=user.session.accessToken).ok()
                    report("password-restart",buildJsonObject {put("passed",true);put("oldPid",oldPid);put("newPid",restarted.process.pid());put("originalBudgetRetained",true)})
                }
            } finally {retained?.close()}
        }
    }

    @Test fun `128 concurrent health requests honor the 120 IP budget across a real process restart`() {
        val (database,secret)=setup()
        SmtpInbox().use { inbox ->
            var oldPid=0L
            DistributionServerProcess(database,secret,inbox.port).use { main ->
                val api=main.ready();oldPid=main.process.pid() // ready consumed one HTTP admission.
                val replies=burst(128) {api.raw("GET","/health")}
                assertEquals(119,replies.count {it.statusCode()==200});assertEquals(9,replies.count {it.statusCode()==429})
                replies.forEach {if(it.statusCode()==429) failure(it,429,"rate_limited") else it.ok()}
            }
            val key=ServerSecrets(ByteArray(32) {(it+29).toByte()}).use {WireBytes.encode(it.keyed("limit:http:127.0.0.1"))}
            val started=DriverManager.getConnection("jdbc:sqlite:$database").use { db ->
                val row=checkNotNull(db.one("SELECT started_at,count FROM rate_limits WHERE bucket=?",key) {it.getLong(1) to it.getInt(2)})
                assertEquals(120,row.second);row.first
            }
            DistributionServerProcess(database,secret,inbox.port).use { restarted ->
                assertNotEquals(oldPid,restarted.process.pid())
                // Console readiness is observed; the actual health response is asserted
                // below as 429, according to the deliberately saturated public policy.
                val api=restarted.ready(checkHealth=false)
                val now=System.currentTimeMillis();assertTrue(now>=started && now<started+60000)
                failure(api.raw("GET","/health"),429,"rate_limited")
                report("http-budget",buildJsonObject {put("passed",true);put("requests",128);put("ok",119);put("rateLimited",9);put("readyRequests",1);put("durableCount",120);put("restartVerified",true)})
            }
        }
    }

    @Test fun `two held real SMTP deliveries reject a third without a connection and recover after release`() {
        val (database,secret)=setup();val entered=CountDownLatch(2);val release=CountDownLatch(1)
        val holding=AtomicBoolean(true);val held=AtomicInteger();val first=AtomicLong()
        SmtpInbox {
            if(holding.get()) {first.compareAndSet(0,System.nanoTime());held.incrementAndGet();entered.countDown();check(release.await(8,TimeUnit.SECONDS))}
        }.use { inbox -> DistributionServerProcess(database,secret,inbox.port).use { main ->
            val api=main.ready();val executor=Executors.newFixedThreadPool(2)
            try {
                val futures=listOf("slot-a@example.test","slot-b@example.test").map { email ->
                    executor.submit<HttpResponse<String>> {api.json("POST","/v1/auth/email/start",EmailStart(email,EmailPurpose.REGISTER))}
                }
                val bothEntered=entered.await(3,TimeUnit.SECONDS)
                if(!bothEntered) report("smtp-precondition-rejected",buildJsonObject {
                    put("acceptedConnections",inbox.acceptedConnections);put("held",held.get());put("pendingData",entered.count)
                    put("receiverFailureKinds",buildJsonArray {inbox.failureKinds.forEach {add(it)}})
                    put("httpStates",buildJsonArray {futures.forEach {future ->
                        add(if(!future.isDone) "pending" else runCatching {"status:"+future.get().statusCode()}.getOrElse {it.javaClass.name})
                    }})
                })
                if(!bothEntered) {
                    val reports=Path.of("build/reports/admission-pressure")
                    Files.writeString(reports.resolve("smtp-client-stacks.log"),Thread.getAllStackTraces().entries
                        .filter {(_,frames)->frames.any {it.className.startsWith("com.xallor.server.ApiClient") || it.className.startsWith("java.net.")}}
                        .joinToString("\n\n") {(thread,frames)->thread.name+"\n"+frames.joinToString("\n") {it.toString()}})
                    val suffix=if(System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
                    val dump=ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","jcmd$suffix").toString(),main.process.pid().toString(),"Thread.print")
                        .redirectErrorStream(true).redirectOutput(reports.resolve("smtp-server-stacks.log").toFile()).start()
                    if(!dump.waitFor(5,TimeUnit.SECONDS)) {dump.destroyForcibly();assertTrue(dump.waitFor(5,TimeUnit.SECONDS))}
                }
                assertTrue(bothEntered,"Two real SMTP DATA deliveries must be held")
                assertEquals(2,inbox.acceptedConnections)
                val third=api.json("POST","/v1/auth/email/start",EmailStart("slot-c@example.test",EmailPurpose.REGISTER))
                failure(third,503,"mail_unavailable");assertEquals(2,held.get());assertEquals(2,inbox.acceptedConnections)
                api.raw("GET","/health").ok()
                val heldMillis=(System.nanoTime()-first.get())/1000000
                assertTrue(heldMillis<4500,"Release must precede the unchanged 5-second SMTP timeout")
                holding.set(false);release.countDown()
                val challenges=futures.map {AuthJson.json.decodeFromString<ChallengeReply>(it.get(10,TimeUnit.SECONDS).ok())}
                val delivered=listOf(inbox.receive(),inbox.receive())
                assertTrue(delivered.all {it.messageIdDomain=="example.test"},"Message-ID must use configured sender domain")
                assertTrue(inbox.helloNames.size==2 && inbox.helloNames.all {it=="example.test"},"EHLO must use configured sender domain")
                val codes=delivered.associateBy {it.recipient}
                listOf("slot-a@example.test","slot-b@example.test").forEachIndexed { i,email ->
                    val verified=AuthJson.json.decodeFromString<EmailVerified>(api.json("POST","/v1/auth/email/verify",EmailVerify(challenges[i].challengeId,codes.getValue(email).code)).ok())
                    assertNotNull(verified.registration)
                }
                api.json("POST","/v1/auth/email/start",EmailStart("slot-d@example.test",EmailPurpose.REGISTER)).ok();inbox.receive()
                assertEquals(3,inbox.acceptedConnections)
                DriverManager.getConnection("jdbc:sqlite:$database").use { db ->
                    assertEquals(1,db.one("SELECT count(*) FROM challenges WHERE email=? AND delivered=0 AND consumed_at IS NOT NULL","slot-c@example.test") {it.getInt(1)})
                }
                report("smtp-capacity",buildJsonObject {put("passed",true);put("heldDeliveries",2);put("rejectedThirdConnections",0);put("heldMillis",heldMillis);put("healthDuringHold",true);put("realCodesVerified",2);put("capacityRecovered",true)})
            } finally {holding.set(false);release.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS))}
        } }
    }
}
