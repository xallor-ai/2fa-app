package com.xallor.app

import android.os.Debug
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.account.AccountKeys
import com.xallor.account.RecoveryKey
import com.xallor.protocol.AccountKeyCodec
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

/** Real ART/BC/Android AEAD execution, not a login UI or backend E2E test. */
@RunWith(AndroidJUnit4::class)
class AccountKeysDeviceTest {
    @Test fun portableKeysAndPasswordChangeOnAndroid() {
        assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = Json.parseToJsonElement(instrumentation.context.assets.open("account-key-v1.json")
            .bufferedReader().use { it.readText() }).jsonObject
        fun text(name: String) = fixture.getValue(name).jsonPrimitive.content
        val bundle = AccountKeyCodec.decode(fixture.getValue("bundle").toString().toByteArray())
        val password = text("password").toCharArray()
        val snapshot = Base64.getUrlDecoder().decode(text("snapshot"))
        val expected = text("plaintext").toByteArray()
        val before = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
        val started = SystemClock.elapsedRealtime()
        val timings = linkedMapOf<String, Long>()
        var stage = started
        AccountKeys.derivePassword(bundle.scope, bundle.password, password).use { derived ->
            timings["passwordDerivationMillis"] = SystemClock.elapsedRealtime() - stage
            derived.authenticationMaterial().use { auth -> auth.useBytes { value ->
                assertArrayEquals(text("authentication").chunked(2).map { it.toInt(16).toByte() }.toByteArray(), value)
            } }
            derived.unlock(bundle).use { root -> assertArrayEquals(expected, root.openSnapshot(snapshot, 7, 23)) }
        }
        stage = SystemClock.elapsedRealtime()
        RecoveryKey.parse(text("recovery").toCharArray()).use { recovery -> recovery.unlock(bundle).use { root ->
            assertArrayEquals(expected, root.openSnapshot(snapshot, 7, 23))
            timings["recoveryUnlockMillis"] = SystemClock.elapsedRealtime() - stage
            stage = SystemClock.elapsedRealtime()
            AccountKeys.changePassword(bundle, root, password).use { change ->
                timings["passwordChangeMillis"] = SystemClock.elapsedRealtime() - stage
                stage = SystemClock.elapsedRealtime()
                AccountKeys.derivePassword(bundle.scope, change.bundle.password, password).use { changed ->
                    timings["changedPasswordDerivationMillis"] = SystemClock.elapsedRealtime() - stage
                    changed.unlock(change.bundle).use { assertArrayEquals(expected, it.openSnapshot(snapshot, 7, 23)) }
                }
                recovery.unlock(change.bundle).use { assertArrayEquals(expected, it.openSnapshot(snapshot, 7, 23)) }
            }
        } }
        password.fill('\u0000')
        val after = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
        val report = buildJsonObject {
            put("passed", true)
            put("scope", "Android emulator ART crypto interoperability and password rewrap; no login UI, network or physical device claim")
            put("api", android.os.Build.VERSION.SDK_INT)
            put("maxJavaHeapBytes", Runtime.getRuntime().maxMemory())
            put("pssBeforeKiB", before); put("pssAfterKiB", after)
            put("pssScope", "Whole test process before/after only; not isolated or peak KDF memory")
            put("totalMillis", SystemClock.elapsedRealtime() - started)
            putJsonObject("timings") { timings.forEach { (name, value) -> put(name, value) } }
        }
        val folder = instrumentation.targetContext.testEvidenceDirectory()
        File(folder, "account-keys.json").writeText(report.toString())
    }
}
