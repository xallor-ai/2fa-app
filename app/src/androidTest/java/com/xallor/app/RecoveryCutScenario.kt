package com.xallor.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Real recovery UI, auth-per-use wrapper and production commit; no product fault hook. */
internal object RecoveryCutScenario {
    fun interrupt(context:Context,cut:String,tap:(String)->Unit,pin:()->Unit,model:()->VaultViewModel,
        oldFiles:Map<String,String>,fixtureUri:String,filename:String,tokenId:String,groupId:String,
        source:String="backup",extraReady:JSONObject=JSONObject(),restoreAction:String="恢复所选令牌",successfulPins:()->Int):Nothing {
        check(source in setOf("backup","cloud"))
        val phase="recovery-$cut";val home=context.noBackupFilesDir
        val evidence=context.testEvidenceDirectory()
        val releaseMain=CountDownLatch(1);val mainTimedOut=AtomicBoolean(false);val mainStarted=AtomicLong(0)
        fun marker(stage:String,extra:JSONObject=JSONObject()) {
            val target=evidence.resolve("$phase-$stage.json").toPath()
            val temp=target.resolveSibling(target.fileName.toString()+".tmp")
            extra.put("phase",phase).put("stage",stage).put("pid",Process.myPid()).put("uid",Process.myUid())
                .put("atUptimeMillis",SystemClock.elapsedRealtime())
                .put("systemPins",successfulPins())
                .put("recoverySource",source)
            temp.toFile().writeText(extra.toString());Files.move(temp,target,ATOMIC_MOVE)
        }
        fun waitPlain(timeout:Long,condition:()->Boolean) {
            val end=SystemClock.elapsedRealtime()+timeout
            while(!condition()) {check(SystemClock.elapsedRealtime()<end) {"Missing recovery boundary $phase"};Thread.sleep(20)}
        }
        val selectorState=RecoverySelectorFixture.state()
        fun selector()=RecoverySelectorFixture.sample(home)
        fun encoded(bytes:ByteArray)=Base64.encodeToString(bytes,Base64.NO_WRAP)
        try {
            val current=model()
            val existing=home.resolve("vault-generations").listFiles()?.map {it.name}?.toSet() ?: emptySet()
            tap(restoreAction);pin()
            // The first system operation creates the real wrapper; the next
            // authentication prompt is still pending while the host takes the lock.
            waitPlain(20000) {home.resolve("vault-generations").listFiles()?.count {it.name !in existing && it.resolve("key-envelope.json").isFile}==1}
            val candidate=home.resolve("vault-generations").listFiles()!!.single {it.name !in existing && it.resolve("key-envelope.json").isFile}
            assertEquals(oldFiles,RecoveryAccountChecks.oldSnapshot(home))
            val original=selector()
            val ready=JSONObject().put("home",home.absolutePath).put("evidence",evidence.absolutePath)
                .put("selectorBeforeBase64",encoded(original.bytes)).put("selectorBeforeExists",original.exists)
                .put("selectorState",selectorState).put("candidateName",candidate.name)
                .put("oldWrapperRequiresAuthentication",current.keyProtection.requiresAuthentication)
                .put("oldFiles",JSONObject(oldFiles)).put("fixtureUri",fixtureUri).put("fixtureFilename",filename)
                .put("tokenId",tokenId).put("groupId",groupId)
            if(source=="cloud") ready.put("cloud",extraReady)
            if(selectorState=="missing") {
                val prior=JSONObject(evidence.resolve("prior-generation.json").readText())
                check(prior.getString("directory") in existing)
                ready.put("priorGeneration",prior).put("generationsEstablished",true)
            }
            marker("ready",ready)
            waitPlain(30000) {evidence.resolve("$phase-held.json").isFile}
            val held=JSONObject(evidence.resolve("$phase-held.json").readText())
            assertNotEquals(Process.myPid(),held.getInt("pid"));assertEquals(Process.myUid(),held.getInt("uid"))
            pin()
            var stack:List<StackTraceElement>?=null
            var observed:List<List<StackTraceElement>> = emptyList()
            try {waitPlain(20000) {
                observed=Thread.getAllStackTraces().values.map {it.toList()}
                stack=observed.firstOrNull {frames ->
                    frames.any {it.className=="com.xallor.sync.VaultReplacement" && it.methodName.startsWith("commit")} &&
                    frames.any {it.className=="com.xallor.sync.VaultLocations" && it.methodName in
                        (if(selectorState!="legacy") setOf("activateRepair","activateRepair\$sync") else setOf("activate","activate\$sync"))} &&
                    frames.any {it.className.endsWith("FileChannelImpl") && it.methodName=="lock"}
                }
                stack!=null
            }} catch(failure:Throwable) {
                marker("stack-observation",JSONObject().put("frames",JSONArray(observed.filter {frames ->
                    frames.any {it.className.startsWith("com.xallor.") || it.className.endsWith("FileChannelImpl")}
                }.take(128).map {frames->JSONArray(frames.take(64).map {it.className+"."+it.methodName})})))
                throw failure
            }
            assertTrue(original.same(selector()));assertEquals(oldFiles,RecoveryAccountChecks.oldSnapshot(home))
            if(selectorState!="legacy") {
                val retained=if(original.exists) RecoverySelectorFixture.retained(original.bytes) else RecoverySelectorFixture.missingRecord()
                assertArrayEquals(retained,candidate.resolve("retained-selection.bin").readBytes())
            }
            val fingerprints=candidate.walkTopDown().filter {it.isFile}.associate {file ->
                file.relativeTo(candidate).invariantSeparatorsPath to MessageDigest.getInstance("SHA-256")
                    .digest(file.readBytes()).joinToString("") {"%02x".format(it)}
            }
            assertTrue(fingerprints.containsKey("key-envelope.json"));assertTrue(fingerprints.containsKey("vault-state/state.bin"))
            val selected=selector()
            marker("before-activation",JSONObject().put("selectorBase64",encoded(selected.bytes)).put("selectorExists",selected.exists)
                .put("selectorState",selectorState).put("candidateFiles",JSONObject(fingerprints))
                .put("commitBlockedOnActualFileLock",true).put("stack",JSONArray(checkNotNull(stack).map {it.className+"."+it.methodName})))
            if(cut=="after") {
                val entered=CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    mainStarted.set(SystemClock.elapsedRealtime())
                    entered.countDown()
                    if(!releaseMain.await(12,TimeUnit.SECONDS)) mainTimedOut.set(true)
                }
                assertTrue(entered.await(3,TimeUnit.SECONDS))
                marker("main-frozen",JSONObject().put("mainBlocked",true).put("maximumBlockMillis",12000)
                    .put("mainBlockStartedMillis",mainStarted.get()).put("mainBlockDeadlineMillis",mainStarted.get()+12000))
                try {
                    waitPlain(10000) {check(!mainTimedOut.get());!selector().same(original)}
                } catch (failure: Throwable) {
                    marker("after-activation-timeout", JSONObject()
                        .put("mainTimedOut", mainTimedOut.get())
                        .put("selectorSameAsOriginal", selector().same(original))
                        .put("recoveryCommitted", current.recoveryCommitted)
                        .put("locked", current.state.value.locked)
                        .put("busy", current.state.value.busy)
                        .put("recoveringKey", current.state.value.recoveringKey)
                        .put("tokenCount", current.state.value.tokens.size))
                    throw failure
                }
                waitPlain(1000) {current.recoveryCommitted}
                assertTrue(current.state.value.recoveringKey);assertTrue(current.state.value.busy)
                assertTrue(current.state.value.locked);assertFalse(mainTimedOut.get());assertEquals(1L,releaseMain.count)
                assertTrue(SystemClock.elapsedRealtime()<mainStarted.get()+12000)
                val activated=selector()
                marker("after-activation",JSONObject().put("selectorBase64",encoded(activated.bytes)).put("selectorExists",activated.exists)
                    .put("selectorState",selectorState).put("committed",true)
                    .put("mainBlocked",true).put("recoveryStillBusy",true))
            }
            waitPlain(if(cut=="after") 8000 else 20000) {false}
            error("Host did not terminate target process")
        } finally {releaseMain.countDown()}
    }
}
