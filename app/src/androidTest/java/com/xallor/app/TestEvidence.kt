package com.xallor.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertTrue
import java.io.File

/** Public fixture artifacts only. Internal storage works with non-root run-as on API 30+. */
internal fun Context.testEvidenceDirectory(): File {
    check(packageName == "com.xallor.app.debug")
    return filesDir.resolve("test-evidence").apply { check(isDirectory || mkdirs()) }
}

/** FLAG_SECURE removal is asynchronous in the compositor, beyond Compose idleness.
 * Light-theme fixtures: at most 20 capture attempts, separated by 150 ms waits. */
internal fun captureVisibleScreenshot(device: UiDevice, file: File) {
    for (attempt in 0 until 20) {
        if (device.takeScreenshot(file)) {
            val bitmap=BitmapFactory.decodeFile(file.path)
            val visible=bitmap!=null && (bitmap.getPixel(bitmap.width/2,bitmap.height/2) and 0x00ffffff)!=0
            bitmap?.recycle()
            if(visible) return
        }
        Thread.sleep(150)
    }
    assertTrue("No readable unprotected screenshot frame within the bounded wait",false)
}
