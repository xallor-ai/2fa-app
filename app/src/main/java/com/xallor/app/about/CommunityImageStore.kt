package com.xallor.app.about

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/** Public, bundled community artwork only. Never use for token/secret QR exports. */
internal fun saveCommunityImage(
    resolver: ContentResolver,
    bitmap: Bitmap,
    write: (Bitmap, OutputStream) -> Boolean = { image, output -> image.compress(Bitmap.CompressFormat.PNG, 100, output) },
): Uri {
    require(!bitmap.isRecycled && bitmap.width in 21..2048 && bitmap.height in 21..2048)
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "xallor-community-${UUID.randomUUID()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Xallor")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        ?: throw IOException("Unable to create community image")
    try {
        val stream = resolver.openOutputStream(uri, "w") ?: throw IOException("Unable to open community image")
        stream.use { if (!write(bitmap, it)) throw IOException("Unable to encode community image") }
        val published = resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        if (published != 1) throw IOException("Unable to publish community image")
        return uri
    } catch (failure: Exception) {
        // A failed encode/close/publish must not leave a visible partial image.
        try { resolver.delete(uri, null, null) } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
        throw failure
    }
}
