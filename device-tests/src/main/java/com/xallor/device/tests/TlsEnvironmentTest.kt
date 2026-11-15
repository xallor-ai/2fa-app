package com.xallor.device.tests

import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Environment control only: default application trust, never an App account proof. */
@RunWith(AndroidJUnit4::class)
class TlsEnvironmentTest {
    @Test fun platformDefaultTrustMatchesDeclaredControl() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        assertEquals("com.xallor.device.tests",context.packageName)
        val args=InstrumentationRegistry.getArguments()
        val caseId=checkNotNull(args.getString("caseId"));require(caseId.matches(Regex("[a-z0-9-]{1,50}")))
        val origin=URI(checkNotNull(args.getString("origin")))
        require(origin.scheme=="https" && origin.host=="127.0.0.1" && origin.port in 1..65535 && origin.rawPath=="/health" && origin.rawQuery==null && origin.rawFragment==null && origin.rawUserInfo==null)
        val expected=checkNotNull(args.getString("expected"));require(expected in setOf("valid","untrusted","wrong-san"))
        val root=checkNotNull(args.getString("rootSha256"));require(root.matches(Regex("[0-9a-f]{64}")))
        val rootExpected=checkNotNull(args.getString("rootExpected")).also {require(it in setOf("true","false"))}.toBoolean()
        val report=JSONObject().put("caseId",caseId).put("scope","Independent UID environment TLS only")
            .put("passed",false).put("expected",expected).put("driverUid",Process.myUid())
            .put("pid",Process.myPid()).put("productPrivateFilesRead",false).put("customTrustManagerUsed",false)
            .put("customHostnameVerifierUsed",false)
        val output=File(context.filesDir,"test-evidence").apply {mkdirs()}
        var connection:HttpsURLConnection?=null
        try {
            val productPresent=try {context.packageManager.getApplicationInfo("com.xallor.app",0);true} catch (_:PackageManager.NameNotFoundException) {false}
            report.put("productInstalled",productPresent);assertFalse("Product must be absent during trust-environment bootstrap",productPresent)
            val manager=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(null as KeyStore?)}
            val present=manager.trustManagers.filterIsInstance<X509TrustManager>().flatMap {it.acceptedIssuers.asList()}.any {
                MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") {byte -> "%02x".format(byte.toInt() and 255)}==root
            }
            report.put("rootPresentInDefaultIssuers",present);assertEquals("Unexpected system trust inventory",rootExpected,present)
            val started=SystemClock.elapsedRealtime()
            connection=origin.toURL().openConnection() as HttpsURLConnection
            connection.connectTimeout=5000;connection.readTimeout=5000;connection.instanceFollowRedirects=false
            var verifiedFailure:Exception?=null
            try {
                val status=connection.responseCode
                val bytes=(if(status<400) connection.inputStream else connection.errorStream).use {it.readBytes()}
                require(bytes.size<=4096)
                report.put("status",status).put("bodySha256",MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it.toInt() and 255)})
                assertEquals("Only the valid control may return an HTTP response","valid",expected)
                assertEquals(200,status)
                assertEquals("{\"ok\":true}",bytes.toString(Charsets.UTF_8))
            } catch (error:Exception) {
                val causes=generateSequence<Throwable>(error) {it.cause}.take(16).toList()
                val verification=causes.any {it is CertificateException || it is CertPathValidatorException} ||
                    (expected=="wrong-san" && causes.any {it is SSLPeerUnverifiedException})
                report.put("failureTypes",JSONArray(causes.map {it.javaClass.name}))
                if(!verification) throw error
                verifiedFailure=error
            }
            report.put("elapsedMillis",SystemClock.elapsedRealtime()-started)
            if(expected=="valid") assertNull("Default TLS rejected valid control",verifiedFailure)
            else assertNotNull("Negative control must fail TLS verification",verifiedFailure)
            report.put("passed",true)
        } finally {
            connection?.disconnect()
            File(output,"tls-$caseId.json").writeText(report.toString(2))
        }
    }
}
