package com.xallor.app.about

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import java.io.InputStream

internal class AboutAndroid(private val activity: Activity) {
    fun configuration(): AboutConfiguration = try {
        activity.assets.open("about/channels.json").use { AboutConfiguration.parse(it.boundedBytes(16_384).toString(Charsets.UTF_8)) }
    } catch (_: Exception) { AboutConfiguration.pending() }

    fun copyEmail(): Boolean = try {
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Xallor support", SUPPORT_EMAIL))
        true
    } catch (_: SecurityException) { false }

    fun email(): Boolean = launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", SUPPORT_EMAIL, null)))
    fun open(destination: ExternalDestination): Boolean = launch(Intent(Intent.ACTION_VIEW, destination.uri.toUri()).apply {
        destination.packageName?.let { setPackage(it) }
    })
    private fun launch(intent: Intent): Boolean = try {
        activity.startActivity(intent); true
    } catch (_: ActivityNotFoundException) { false }
      catch (_: SecurityException) { false }

    /** Bundled QR image only. Bound compressed bytes and decoded dimensions before allocation. */
    fun qr(asset: String): Bitmap? = try {
        require(asset.matches(Regex("community-[a-z0-9-]{1,40}\\.png")))
        activity.assets.open("about/$asset").use(::decodeCommunityQr)
    } catch (_: Exception) { null }

    fun saveQr(bitmap: Bitmap): Boolean = try {
        saveCommunityImage(activity.contentResolver, bitmap)
        true
    } catch (_: Exception) { false }
}

internal fun decodeCommunityQr(input: InputStream): Bitmap? = try {
        val bytes = input.boundedBytes(1_048_576)
        require(bytes.take(8).toByteArray().contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 21..2048 && bounds.outHeight in 21..2048)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) { null }

private fun InputStream.boundedBytes(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= limit)
        output.write(buffer, 0, count)
    }
}
