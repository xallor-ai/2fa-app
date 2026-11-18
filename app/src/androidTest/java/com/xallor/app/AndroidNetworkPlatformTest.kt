package com.xallor.app

import android.security.NetworkSecurityPolicy
import android.os.Build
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
            .put("api", Build.VERSION.SDK_INT).put("osRelease", Build.VERSION.RELEASE)
            .put("osCodename", Build.VERSION.CODENAME).put("buildFingerprint", Build.FINGERPRINT)
            .put("packageName", context.packageName).put("targetSdk", context.applicationInfo.targetSdkVersion)
            .put("appVersion", BuildConfig.VERSION_NAME).put("appVersionCode", BuildConfig.VERSION_CODE)
            .put("hostLookupScope", "Literal framework policy lookup; no DNS or IP alias equivalence inferred")
        try {
            assertEquals("Installed target package must use the migrated target", 37, context.applicationInfo.targetSdkVersion)
            val policy = NetworkSecurityPolicy.getInstance()
            val global = policy.isCleartextTrafficPermitted()
            report.put("globalCleartextPermitted", global)
            assertFalse("Global Android cleartext policy must remain disabled", global)
            val type = Class.forName("okhttp3.internal.platform.Platform", true, context.classLoader)
            val platform = type.getMethod("get").invoke(null)
            report.put("platformClass", platform.javaClass.name)
            val values = JSONArray()
            for (host in listOf("untrusted.example.invalid", "localhost", "localhost.", "LOCALHOST",
                "ip6-localhost", "127.0.0.1", "127.0.0.2", "::1", "[::1]")) {
                val framework = policy.isCleartextTrafficPermitted(host)
                val actual = type.getMethod("isCleartextTrafficPermitted", String::class.java).invoke(platform, host) as Boolean
                val expected = host == "127.0.0.1"
                values.put(JSONObject().put("host", host).put("expected", expected)
                    .put("framework", framework).put("httpPlatform", actual))
                report.put("policy", values)
                // The checked-in debug policy permits only this literal address;
                // Its explicit loopback domain suppresses the implicit localhost
                // fallback in the reviewed Android 17 source. These are regression
                // expectations, not a claim about an unexecuted device/runtime.
                // IPv6 forms are separately probed; no DNS or textual alias grants.
                assertEquals("Unexpected Android policy for $host", expected, framework)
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
