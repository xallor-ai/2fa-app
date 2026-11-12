package com.xallor.app.transfer

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import java.io.FileNotFoundException

internal object QrImageTransfer {
    fun files(context: Context) = ExpiringQrFiles(context.cacheDir.resolve("qr-transfers")) {
        QrTime(Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
            SystemClock.elapsedRealtime(), System.currentTimeMillis())
    }

    fun create(context: Context, bitmap: Bitmap): Uri {
        require(bitmap.width in 1..2048 && bitmap.height in 1..2048)
        val name = files(context).create { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.Builder().scheme("content").authority("${context.packageName}.files").appendPath("qr").appendPath(name).build()
    }

    fun name(context: Context, uri: Uri): String {
        val name = uri.pathSegments.getOrNull(1)
        if (uri.scheme != "content" || uri.authority != "${context.packageName}.files" ||
            uri.pathSegments.size != 2 || uri.pathSegments.first() != "qr" || name == null ||
            uri.encodedPath != "/qr/$name" || uri.encodedQuery != null || uri.encodedFragment != null)
            throw FileNotFoundException("QR image unavailable")
        return name
    }

    fun discard(context: Context, uri: Uri) {
        // Access-time expiry remains enforced even when best-effort deletion fails.
        runCatching { files(context).discard(name(context, uri)) }
    }

    fun startupCleanup(context: Context) {
        files(context).cleanup()
        // Older versions used an unrestricted FileProvider cache with no durable expiry.
        val legacy = context.cacheDir.resolve("transfer")
        if (legacy.canonicalFile.parentFile == context.cacheDir.canonicalFile && legacy.canonicalFile.name == "transfer") legacy.canonicalFile.listFiles()?.forEach {
            if (!it.isDirectory && it.canonicalFile == it.absoluteFile) it.delete()
        }
    }
}
