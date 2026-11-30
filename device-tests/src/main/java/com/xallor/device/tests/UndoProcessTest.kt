package com.xallor.device.tests

import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A persistent, self-instrumented driver survives force-stop of the app under test. */
@RunWith(AndroidJUnit4::class)
class UndoProcessTest {
    private val app = "com.xallor.app.debug"
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun find(text: String, timeout: Long = 15000): UiObject2 =
        requireNotNull(device.wait(Until.findObject(By.text(text)), timeout)) { "Missing test UI: $text" }
    private fun startApp() = device.executeShellCommand("am start -n $app/com.xallor.app.MainActivity")

    @Test fun undoInReopenedAppWithinRealDeadline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.xallor.device.tests", context.packageName)
        val evidence = File(context.getExternalFilesDir(null), "test-evidence").apply { mkdirs() }
        val config = Configurator.getInstance()
        val oldIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 100
        val driverPid = Process.myPid()
        val timing = JSONObject().put("driverPid", driverPid).put("passed", false)
        try {
            startApp()
            find("undo-user")
            val beforePid = device.executeShellCommand("pidof $app").trim()
            assertTrue(beforePid.isNotEmpty())
            find("GitHub").click()
            for (attempt in 0..3) {
                if (device.findObject(By.text("删除账号")) != null) break
                device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                    device.displayWidth / 2, device.displayHeight / 3, 12)
            }
            val deleteText = find("删除账号")
            var delete: UiObject2? = deleteText
            while (delete != null && !delete.isClickable) delete = delete.parent
            checkNotNull(delete) { "Delete action has no clickable ancestor" }
            timing.put("deleteBounds", delete.visibleBounds.toShortString()).put("deleteEnabled", delete.isEnabled)
            val beforeDelete = SystemClock.elapsedRealtime()
            timing.put("beforeDeleteElapsed", beforeDelete).put("previousAppPid", beforePid)
            device.waitForIdle()
            SystemClock.sleep(150)
            delete.click()
            device.waitForIdle()
            find("撤销")
            timing.put("undoVisibleElapsed", SystemClock.elapsedRealtime())
            assertFalse(device.hasObject(By.text("undo-user")))
            device.executeShellCommand("am force-stop $app")
            assertTrue(device.wait(Until.gone(By.text("撤销")), 3000))
            startApp()
            timing.put("startCommandFinishedElapsed", SystemClock.elapsedRealtime())
            val remaining = 10000 - (SystemClock.elapsedRealtime() - beforeDelete)
            assertTrue("Driver did not reopen before the production deadline", remaining > 0)
            val undo = find("撤销", remaining)
            timing.put("beforeUndoClickElapsed", SystemClock.elapsedRealtime())
            assertTrue(SystemClock.elapsedRealtime() - beforeDelete < 10000)
            undo.click()
            find("undo-user")
            timing.put("restoredVisibleElapsed", SystemClock.elapsedRealtime())
            val afterPid = device.executeShellCommand("pidof $app").trim()
            assertTrue(afterPid.isNotEmpty())
            assertNotEquals(beforePid, afterPid)
            assertEquals(driverPid, Process.myPid())
            timing.put("reopenedAppPid", afterPid).put("passed", true)
            device.dumpWindowHierarchy(File(evidence, "restored-ui.xml"))
        } catch (failure: Throwable) {
            timing.put("failureType", failure.javaClass.name)
            runCatching { device.dumpWindowHierarchy(File(evidence, "failure-ui.xml")) }
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        } finally {
            File(evidence, "driver.json").writeText(timing.toString())
            config.waitForIdleTimeout = oldIdle
        }
    }
}
