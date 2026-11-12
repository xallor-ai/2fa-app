package com.xallor.device.tests

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException
import java.security.MessageDigest

/** A different UID reads actual grants and survives killing the provider process. */
@RunWith(AndroidJUnit4::class)
class QrExpiryProcessTest {
    @Test fun grantedPngSurvivesProcessDeathButNotOriginalThirtySecondDeadline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.xallor.device.tests", context.packageName)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val app = "com.xallor.app.debug"
        val fixture = JSONObject(requireNotNull(context.contentResolver.call(
            Uri.parse("content://$app.qr-expiry-fixture"), "prepare", null, null)?.getString("fixture")))
        assertTrue(fixture.getBoolean("publicFixtureOnly"))
        assertTrue(fixture.getBoolean("grantAfterReceiverStarted"))
        assertNotEquals(fixture.getInt("producerUid"), Process.myUid())
        val uri = Uri.parse(fixture.getString("uri"))
        val second = Uri.parse(fixture.getString("secondUri"))
        val ungranted = Uri.parse(fixture.getString("ungrantedUri"))
        val deadline = fixture.getLong("deadlineElapsed")
        val record = JSONObject().put("passed", false).put("driverPid", Process.myPid())
            .put("driverUid", Process.myUid()).put("producerUid", fixture.getInt("producerUid"))
        val folder = context.filesDir.resolve("test-evidence").apply { mkdirs() }
        fun readImage(): String = context.contentResolver.openInputStream(uri)!!.use {
            val bytes = it.readBytes()
            assertTrue(bytes.size in 8..1_048_576)
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), bytes.copyOfRange(0, 8))
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { b -> "%02x".format(b) }
        }
        fun pid(): String = device.executeShellCommand("pidof $app").trim()
        fun killProvider(): String {
            val before = pid()
            assertTrue("Expected one provider process", before.matches(Regex("[0-9]+")))
            val response = context.contentResolver.call(Uri.parse("content://$app.qr-expiry-fixture"), "terminate", null, null)
            assertEquals(before.toInt(), requireNotNull(response).getInt("pid"))
            val until = SystemClock.elapsedRealtime() + 3000
            while (pid() == before && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50)
            assertNotEquals(before, pid())
            return before
        }
        try {
            assertEquals(PackageManager.PERMISSION_GRANTED, context.checkUriPermission(uri,
                Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION))
            assertEquals(fixture.getString("sha256"), readImage())
            try { context.contentResolver.openInputStream(ungranted)?.close(); fail("Ungranted image readable") }
            catch (_: SecurityException) { }
            try { context.contentResolver.openOutputStream(uri, "w")?.close(); fail("Read grant permitted a write") }
            catch (_: SecurityException) { }
            record.put("initialGrantVerified", true).put("liveRead", true)
                .put("ungrantedDenied", true).put("writeDenied", true)
            val before = killProvider()
            assertTrue("Production lifetime elapsed before reopen", SystemClock.elapsedRealtime() < deadline)
            assertEquals(fixture.getString("sha256"), readImage())
            assertNotEquals(before, pid())
            record.put("beforeDeathPid", before).put("reopenedProviderPid", pid())
                .put("liveReadAcrossDeath", true).put("termination", "debug fixture self SIGKILL; observed PID change")
            assertEquals("", device.executeShellCommand("run-as $app ls cache/transfer").trim())
            assertFalse(device.executeShellCommand("run-as $app ls cache/qr-transfers").contains("public-orphan.pending"))
            SystemClock.sleep((deadline + 200 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            // The grant is still present: expiry must be enforced by the provider itself.
            assertEquals(PackageManager.PERMISSION_GRANTED, context.checkUriPermission(uri,
                Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION))
            try { context.contentResolver.openInputStream(uri)?.close(); fail("Expired image readable") }
            catch (_: FileNotFoundException) { }
            assertNull(context.contentResolver.getType(uri))
            assertNull(context.contentResolver.query(uri, null, null, null, null))
            record.put("expiredReadDeniedWithGrant", true).put("grantVerifiedBeforeReadAndAfterDeadline", true)
                .put("expiryObservedElapsed", SystemClock.elapsedRealtime())
            val beforeStartup = killProvider()
            device.executeShellCommand("am start -W -n $app/com.xallor.app.MainActivity")
            assertNotNull(device.wait(Until.findObject(By.text("暂无令牌")), 15000))
            assertNotEquals(beforeStartup, pid())
            assertEquals("", device.executeShellCommand("run-as $app ls cache/qr-transfers").trim())
            assertEquals("preserve-public-sentinel", device.executeShellCommand("run-as $app cat cache/qr-outside-public-sentinel.txt").trim())
            assertNull(context.contentResolver.getType(second))
            record.put("startupClearedUnaccessedExpiredImage", true).put("legacyAndPendingCleaned", true)
                .put("outsideSentinelPreserved", true).put("passed", true)
        } finally { folder.resolve("qr-expiry-driver.json").writeText(record.toString(2)) }
    }
}
