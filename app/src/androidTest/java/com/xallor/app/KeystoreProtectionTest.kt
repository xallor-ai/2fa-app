package com.xallor.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.security.DeviceVaultKey
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real AndroidKeyStore. Isolated wrapper directory; never changes the app's live vault. */
@RunWith(AndroidJUnit4::class)
class KeystoreProtectionTest {
    private lateinit var directory: File
    private lateinit var protection: DeviceVaultKey
    private lateinit var activity: ActivityScenario<MainActivity>
    private val aliases = mutableSetOf<String>()

    @Before fun setUp() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(base.cacheDir, "keystore-test-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        protection = DeviceVaultKey(isolated)
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tearDown() {
        activity.close()
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        aliases.forEach { if (keys.containsAlias(it)) keys.deleteEntry(it) }
        directory.deleteRecursively()
    }

    private fun perform(change: Boolean = false): Result<ByteArray> {
        val completion = CountDownLatch(1)
        var answer: Result<ByteArray>? = null
        activity.onActivity { host ->
            val callback: (Result<ByteArray>) -> Unit = { answer = it; completion.countDown() }
            if (change) protection.changeProtection(host, false, callback) else protection.open(host, false, callback)
        }
        assertTrue("Keystore operation did not complete", completion.await(10, TimeUnit.SECONDS))
        val wrapper = directory.resolve("key-envelope.json")
        runCatching { aliases += JSONObject(wrapper.readText()).getString("alias") }
        return checkNotNull(answer)
    }

    @Test fun realKeyCanReopenAndRewrapWithoutChangingDataKey() {
        val first = perform().getOrThrow()
        val reopened = perform().getOrThrow()
        val previous = JSONObject(directory.resolve("key-envelope.json").readText()).getString("alias")
        val rewrapped = perform(change = true).getOrThrow()
        try {
            assertEquals(32, first.size)
            assertArrayEquals(first, reopened)
            assertArrayEquals(first, rewrapped)
            assertFalse(protection.requiresAuthentication)
            assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(previous))
            assertFalse(directory.resolve("key-envelope.json").readText().contains(android.util.Base64.encodeToString(first, android.util.Base64.NO_WRAP)))
        } finally { first.fill(0); reopened.fill(0); rewrapped.fill(0) }
    }

    @Test fun corruptWrapperCannotBeOverwrittenByChangingProtection() {
        perform().getOrThrow().fill(0)
        val file = directory.resolve("key-envelope.json")
        val corrupt = JSONObject(file.readText()).put("version", 99).toString()
        file.writeText(corrupt)
        assertTrue(perform(change = true).isFailure)
        assertEquals(corrupt, file.readText())
        assertFalse(protection.authenticating)
    }

    @Test fun oversizedWrapperIsRejectedAndPreserved() {
        val file = directory.resolve("key-envelope.json")
        val corrupt = " ".repeat(4097)
        file.writeText(corrupt)
        assertTrue(perform().isFailure)
        assertTrue(perform(change = true).isFailure)
        assertEquals(corrupt, file.readText())
    }

    @Test fun missingKeystoreKeyFailsClosedWithoutReplacingWrapper() {
        perform().getOrThrow().fill(0)
        val file = directory.resolve("key-envelope.json")
        val before = file.readBytes()
        val alias = JSONObject(file.readText()).getString("alias")
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        assertTrue(perform().isFailure)
        assertTrue(perform(change = true).isFailure)
        assertArrayEquals(before, file.readBytes())
        assertFalse(protection.authenticating)
    }

    @Test fun missingWrapperWithExistingVaultCannotCreateOrRewrapANewKey() {
        perform().getOrThrow().fill(0)
        val wrapper = directory.resolve("key-envelope.json")
        val original = directory.resolve("vault-state/state.bin")
        original.parentFile!!.mkdirs(); original.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(wrapper.delete())
        assertTrue(perform().exceptionOrNull() is com.xallor.app.security.DeviceKeyUnavailableException)
        assertTrue(perform(change = true).exceptionOrNull() is com.xallor.app.security.DeviceKeyUnavailableException)
        assertFalse(wrapper.exists()); assertArrayEquals(byteArrayOf(1, 2, 3), original.readBytes())
    }

    @Test fun replacementProofRequiresRealUnwrapAndRejectsChangedEnvelope() {
        perform().getOrThrow().fill(0)
        assertTrue(runCatching { protection.verifyUnchangedEnvelope() }.isFailure)
        perform().getOrThrow().fill(0)
        protection.verifyUnchangedEnvelope()
        val wrapper = directory.resolve("key-envelope.json")
        wrapper.appendText(" ") // Valid JSON with different bytes must invalidate the captured proof.
        assertTrue(runCatching { protection.verifyUnchangedEnvelope() }.isFailure)
        perform().getOrThrow().fill(0)
        protection.verifyUnchangedEnvelope(); protection.cancel()
        assertTrue(runCatching { protection.verifyUnchangedEnvelope() }.isFailure)
    }
}
