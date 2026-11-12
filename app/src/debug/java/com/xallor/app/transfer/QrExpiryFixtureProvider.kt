package com.xallor.app.transfer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.json.JSONObject
import java.security.MessageDigest

/** Debug-only, same-signature driver fixture. No caller-supplied data or vault access. */
class QrExpiryFixtureProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        // ContentProvider.call does not enforce manifest read/write permissions itself.
        app.enforceCallingPermission("${app.packageName}.permission.QR_EXPIRY_FIXTURE", "Test driver only")
        val receiver = "com.xallor.device.tests"
        check(app.packageManager.getPackagesForUid(Binder.getCallingUid())?.contains(receiver) == true)
        require(method in setOf("prepare", "terminate") && arg == null && extras == null)
        check(app.packageName == "com.xallor.app.debug")
        if (method == "terminate") {
            // Return and release the Binder call before terminating this process with SIGKILL.
            // No target PID, vault mutation, time adjustment or cleanup can be supplied by the driver.
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 150)
            return Bundle().apply { putInt("pid", Process.myPid()) }
        }
        val identity = Binder.clearCallingIdentity()
        return try {
            val matrix = MultiFormatWriter().encode("https://example.com/xallor-qr-expiry", BarcodeFormat.QR_CODE, 128, 128)
            val bitmap = Bitmap.createBitmap(IntArray(128 * 128) {
                if (matrix[it % 128, it / 128]) 0xff000000.toInt() else 0xffffffff.toInt()
            }, 128, 128, Bitmap.Config.ARGB_8888)
            val images = try { List(3) { QrImageTransfer.create(app, bitmap) } } finally { bitmap.recycle() }
            // Grant after the receiving instrumentation has started; starting it can revoke old grants.
            images.take(2).forEach { app.grantUriPermission(receiver, it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val bytes = app.contentResolver.openInputStream(images.first())!!.use { it.readBytes() }
            app.cacheDir.resolve("qr-outside-public-sentinel.txt").writeText("preserve-public-sentinel")
            app.cacheDir.resolve("transfer").apply { mkdirs() }.resolve("legacy-public-fixture.png").writeBytes(bytes)
            app.cacheDir.resolve("qr-transfers/public-orphan.pending").writeBytes(bytes)
            val deadline = images.maxOf { QrImageTransfer.name(app, it).split('_')[2].toLong() + ExpiringQrFiles.TTL_MILLIS }
            val fixture = JSONObject().put("uri", images[0].toString()).put("secondUri", images[1].toString())
                .put("ungrantedUri", images[2].toString())
                .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
                .put("deadlineElapsed", deadline).put("producerUid", Process.myUid()).put("producerPid", Process.myPid())
                .put("publicFixtureOnly", true).put("grantAfterReceiverStarted", true).toString(2)
            app.filesDir.resolve("test-evidence").apply { mkdirs() }.resolve("qr-expiry-seed.json").writeText(fixture)
            Bundle().apply { putString("fixture", fixture) }
        } finally { Binder.restoreCallingIdentity(identity) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
