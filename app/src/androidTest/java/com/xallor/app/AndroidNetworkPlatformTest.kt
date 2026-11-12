package com.xallor.app

import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Read the installed app's runtime via its class loader. Do not add an OkHttp
 * test dependency: that would hide a wrong artifact in the app under test.
 * This is actual framework policy integration, not a TLS handshake test. */
@RunWith(AndroidJUnit4::class)
class AndroidNetworkPlatformTest {
    @Test fun installedHttpPlatformHonorsAndroidCleartextPolicy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.xallor.app.debug")
        val report = JSONObject().put("passed", false).put("networkRequestsSent", false)
        try {
            val type = Class.forName("okhttp3.internal.platform.Platform", true, context.classLoader)
            val platform = type.getMethod("get").invoke(null)
            report.put("platformClass", platform.javaClass.name)
            val values = JSONArray()
            for (host in listOf("untrusted.example.invalid", "127.0.0.1", "localhost")) {
                val framework = NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)
                val actual = type.getMethod("isCleartextTrafficPermitted", String::class.java).invoke(platform, host) as Boolean
                values.put(JSONObject().put("host", host).put("framework", framework).put("httpPlatform", actual))
                report.put("policy", values)
                // The checked-in debug policy permits only this literal address;
                // localhost is intentionally NOT a second exception.
                assertEquals("Unexpected Android policy for $host", host == "127.0.0.1", framework)
                assertEquals("HTTP platform ignored Android policy for $host", framework, actual)
            }
            assertTrue("Android must not use a JVM platform fallback",
                platform.javaClass.name.startsWith("okhttp3.internal.platform.Android"))
            report.put("passed", true)
        } finally {
            context.testEvidenceDirectory().resolve("network-platform.json").writeText(report.toString(2))
        }
    }
}
