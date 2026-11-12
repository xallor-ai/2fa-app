package com.xallor.app

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import java.util.regex.Pattern

internal object SystemPermissionUi {
    private val controllers=setOf("com.android.permissioncontroller","com.google.android.permissioncontroller")
    private fun capture(device:UiDevice,name:String,buttonId:String) {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        if(context.packageName!="com.xallor.app.debug") return
        val directory=context.testEvidenceDirectory()
        try {
            PermissionDiagnostics.writeWindow(device,directory.resolve("$name.xml"))
            directory.resolve("$name.json").writeText(org.json.JSONObject().put("requestedButton",buttonId)
                .put("api",android.os.Build.VERSION.SDK_INT)
                .put("currentPackage",device.currentPackageName.let {if(it==context.packageName || it in controllers) it else "other"})
                .put("windowContentsRecorded",false)
                .put("cameraGranted",androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.CAMERA)==android.content.pm.PackageManager.PERMISSION_GRANTED).toString(2))
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("dumpsys package ${context.packageName}")).use {input ->
                directory.resolve("permission-package.txt").writeText(input.bufferedReader().readText())
            }
        } catch(error:Exception) {
            // Preserve the original failing permission predicate even if diagnostics fail.
            runCatching {directory.resolve("permission-diagnostic-error.json").writeText(org.json.JSONObject()
                .put("errorType",error.javaClass.simpleName).put("windowContentsRecorded",false).toString())}
        }
    }
    fun choose(buttonId: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val packages=controllers.joinToString("|") {Pattern.quote(it)}
        val selector = By.pkg(Pattern.compile(packages)).res(Pattern.compile(".*:id/" + Pattern.quote(buttonId)))
        val present=device.wait(Until.hasObject(selector), 15000)
        if(!present) capture(device,"permission-missing",buttonId)
        assertTrue("System permission button missing",present)
        // Accessibility exposes buttons before the permission window's entry transition ends.
        // Wait once for the real window, then re-query its final bounds; never grant via shell.
        SystemClock.sleep(750)
        device.waitForIdle()
        val button = device.findObject(selector)
        assertNotNull(button)
        button!!.click()
        val dismissed = device.wait(Until.gone(selector), 15000)
        if (!dismissed) capture(device,"permission-failure",buttonId)
        assertTrue("System permission choice did not dismiss the dialog", dismissed)
    }
}
