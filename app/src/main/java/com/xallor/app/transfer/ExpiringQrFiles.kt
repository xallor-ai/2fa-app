package com.xallor.app.transfer

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

internal data class QrTime(val boot: Int, val elapsed: Long, val wall: Long) {
    init { require(boot >= 0 && elapsed >= 0 && wall > 0) }
}

/** Private cache capabilities. Expiry survives process death; clocks cannot extend a lease. */
internal class ExpiringQrFiles(private val directory: File, private val now: () -> QrTime) {
    companion object {
        const val TTL_MILLIS = 30_000L
        const val MAX_BYTES = 1_048_576L
        private val lock = Any()
        private val namePattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}_([0-9]{1,10})_([0-9]{1,19})_([0-9]{1,19})\\.png")
        private fun issued(name: String): QrTime? = runCatching {
            if (name.length > 128) return@runCatching null
            val match = namePattern.matchEntire(name) ?: return@runCatching null
            QrTime(match.groupValues[1].toInt(), match.groupValues[2].toLong(), match.groupValues[3].toLong())
        }.getOrNull()
        private fun live(issued: QrTime, current: QrTime): Boolean =
            issued.boot == current.boot && current.elapsed >= issued.elapsed && current.wall >= issued.wall &&
                current.elapsed - issued.elapsed < TTL_MILLIS && current.wall - issued.wall < TTL_MILLIS
    }

    private fun root(): File {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("QR cache unavailable")
        val canonical = directory.canonicalFile
        if (canonical.parentFile != directory.absoluteFile.parentFile.canonicalFile || canonical.name != directory.name)
            throw IOException("Invalid QR cache")
        return canonical
    }

    fun create(encode: (OutputStream) -> Boolean): String = synchronized(lock) {
        cleanup()
        val folder = root()
        val temporary = File.createTempFile("qr-", ".pending", folder)
        try {
            FileOutputStream(temporary).use { file ->
                val bounded = object : OutputStream() {
                    private var written = 0L
                    override fun write(value: Int) { reserve(1); file.write(value) }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
                        reserve(length); file.write(bytes, offset, length)
                    }
                    private fun reserve(length: Int) {
                        if (written + length > MAX_BYTES) throw IOException("QR image too large")
                        written += length
                    }
                }
                if (!encode(bounded) || temporary.length() == 0L) throw IOException("QR encoding failed")
                file.fd.sync()
            }
            val stamp = now()
            val name = "${UUID.randomUUID()}_${stamp.boot}_${stamp.elapsed}_${stamp.wall}.png"
            val target = File(folder, name)
            if (target.exists() || !temporary.renameTo(target)) throw IOException("QR publication failed")
            name
        } finally { temporary.delete() }
    }

    fun <T> withLiveFile(name: String, action: (File) -> T): T = synchronized(lock) {
        val stamp = issued(name) ?: throw FileNotFoundException("QR image unavailable")
        val folder = root()
        val file = File(folder, name)
        if (file.canonicalFile != file.absoluteFile || !file.isFile || file.length() !in 1..MAX_BYTES)
            throw FileNotFoundException("QR image unavailable")
        if (!live(stamp, now())) {
            file.delete()
            throw FileNotFoundException("QR image expired")
        }
        action(file)
    }

    fun discard(name: String) = synchronized(lock) {
        if (issued(name) != null) {
            val file = File(root(), name)
            if (file.canonicalFile == file.absoluteFile) file.delete()
        }
        Unit
    }

    fun cleanup() = synchronized(lock) {
        val stamp = now()
        root().listFiles()?.forEach { file ->
            // Never recurse or follow a link out of this app-owned cache directory.
            if (file.canonicalFile == file.absoluteFile && !file.isDirectory &&
                (issued(file.name)?.let { live(it, stamp) } != true || file.length() !in 1..MAX_BYTES)) file.delete()
        }
    }
}
