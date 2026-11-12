package com.xallor.importer

import com.xallor.model.*
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64

enum class MigrationSkip { UNSUPPORTED_TYPE, UNSUPPORTED_ALGORITHM, UNSUPPORTED_DIGITS, INVALID_ENTRY }

class MigrationItem(val token: TokenEntry?, val skipped: MigrationSkip?) : Closeable {
    init { require((token == null) != (skipped == null)) }
    override fun close() { token?.close() }
    override fun toString() = "MigrationItem([REDACTED])"
}

class MigrationPage internal constructor(
    val batchId: Int, val total: Int, val index: Int,
    val items: List<MigrationItem>, internal val fingerprint: ByteArray,
) : Closeable {
    override fun close() { items.forEach { it.close() }; fingerprint.fill(0) }
    override fun toString() = "MigrationPage([REDACTED])"
}

/** Bounded local decoder for the de-facto Google export wire format, not a cloud API. */
object GoogleMigration {
    fun parse(text: String): MigrationPage {
        val uri = OtpUri.checkedUri(text)
        if (uri.scheme != "otpauth-migration" || uri.host != "offline" || uri.port != -1 ||
            uri.rawUserInfo != null || uri.rawFragment != null || !uri.rawPath.isNullOrEmpty()) invalid()
        val params = OtpUri.queryParameters(uri.rawQuery ?: invalid())
        if (params.keys != setOf("data")) invalid()
        val payload = try { Base64.getDecoder().decode(params.getValue("data")) } catch (_: IllegalArgumentException) { invalid() }
        if (payload.size > 24576) { payload.fill(0); invalid() }
        val items = mutableListOf<MigrationItem>()
        try {
            val reader = ProtoReader(payload)
            val seen = mutableSetOf<Int>()
            var version = 0
            var total = 0
            var index = 0
            var batchId = 0
            while (reader.hasMore) {
                val tag = reader.tag()
                if (tag.field != 1 && tag.field in 2..5 && !seen.add(tag.field)) invalid()
                when (tag.field) {
                    1 -> {
                        if (items.size >= 1000) invalid()
                        val bytes = reader.bytes(tag)
                        try { items += parseItem(bytes) } finally { bytes.fill(0) }
                    }
                    2 -> version = reader.int32(tag)
                    3 -> total = reader.int32(tag)
                    4 -> index = reader.int32(tag)
                    5 -> batchId = reader.int32(tag)
                    else -> reader.skip(tag)
                }
            }
            if (version != 1 || total !in 1..100 || index !in 0 until total || items.isEmpty()) invalid()
            return MigrationPage(batchId, total, index, items.toList(), MessageDigest.getInstance("SHA-256").digest(payload))
        } catch (e: Exception) {
            items.forEach { it.close() }
            if (e is ImportException) throw e
            invalid()
        } finally { payload.fill(0) }
    }

    private fun parseItem(payload: ByteArray): MigrationItem {
        val reader = ProtoReader(payload)
        val seen = mutableSetOf<Int>()
        var secret = byteArrayOf()
        var name = ""
        var issuer = ""
        var algorithm = 0L
        var digits = 0L
        var type = 0L
        try {
            while (reader.hasMore) {
                val tag = reader.tag()
                if (tag.field in 1..7 && !seen.add(tag.field)) invalid()
                when (tag.field) {
                    1 -> secret = reader.bytes(tag)
                    2 -> name = reader.string(tag)
                    3 -> issuer = reader.string(tag)
                    4 -> algorithm = reader.integer(tag)
                    5 -> digits = reader.integer(tag)
                    6 -> type = reader.integer(tag)
                    7 -> reader.integer(tag)
                    else -> reader.skip(tag)
                }
            }
            val skip = when {
                type != 2L -> MigrationSkip.UNSUPPORTED_TYPE
                algorithm !in 1..3 -> MigrationSkip.UNSUPPORTED_ALGORITHM
                digits !in 1..2 -> MigrationSkip.UNSUPPORTED_DIGITS
                secret.size !in 10..128 || !validLabel(issuer, true) || !validLabel(name) -> MigrationSkip.INVALID_ENTRY
                else -> null
            }
            if (skip != null) return MigrationItem(null, skip)
            // Google exports often include issuer in name. Preserve unrelated/custom colons.
            val account = if (issuer.isNotEmpty() && name.startsWith("$issuer:")) name.removePrefix("$issuer:").trim() else name
            if (!validLabel(account) || account.contains(':') || issuer.contains(':')) return MigrationItem(null, MigrationSkip.INVALID_ENTRY)
            val params = OtpParameters(OtpAlgorithm.entries[(algorithm - 1).toInt()], if (digits == 1L) 6 else 8)
            return MigrationItem(TokenEntry(issuer, account, SecretBytes(secret), params), null)
        } finally { secret.fill(0) }
    }

    private fun invalid(): Nothing = throw ImportException(ImportError.INVALID_BATCH)

    private data class Tag(val field: Int, val wire: Int)

    private class ProtoReader(private val bytes: ByteArray) {
        private var position = 0
        val hasMore get() = position < bytes.size
        fun tag(): Tag {
            val tag = varint()
            if (tag <= 0 || tag > Int.MAX_VALUE) invalid()
            val field = (tag ushr 3).toInt()
            if (field == 0) invalid()
            return Tag(field, (tag and 7).toInt())
        }
        fun integer(tag: Tag): Long { if (tag.wire != 0) invalid(); return varint() }
        fun int32(tag: Tag): Int {
            val number = integer(tag)
            if (number !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) invalid()
            return number.toInt()
        }
        fun bytes(tag: Tag): ByteArray {
            if (tag.wire != 2) invalid()
            val length = varint()
            if (length < 0 || length > bytes.size - position) invalid()
            return bytes.copyOfRange(position, position + length.toInt()).also { position += length.toInt() }
        }
        fun string(tag: Tag): String {
            val value = bytes(tag)
            return try {
                if (value.size > 1024) invalid()
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString()
            } finally { value.fill(0) }
        }
        fun skip(tag: Tag) {
            when (tag.wire) {
                0 -> varint()
                1 -> advance(8)
                2 -> { val length = varint(); if (length < 0 || length > bytes.size - position) invalid(); advance(length.toInt()) }
                5 -> advance(4)
                else -> invalid()
            }
        }
        private fun advance(count: Int) { if (count > bytes.size - position) invalid(); position += count }
        private fun varint(): Long {
            var result = 0L
            for (i in 0..9) {
                if (!hasMore) invalid()
                val byte = bytes[position++].toInt() and 255
                if (i == 9 && byte > 1) invalid()
                result = result or ((byte and 127).toLong() shl (7 * i))
                if (byte and 128 == 0) return result
            }
            invalid()
        }
    }
}

/** Owns accepted page secrets until takeComplete transfers them; cancel/lock must call close. */
class MigrationBatch : Closeable {
    private val pages = sortedMapOf<Int, MigrationPage>()
    val received: Int get() = pages.size
    val expected: Int get() = pages.values.firstOrNull()?.total ?: 0
    val isComplete: Boolean get() = expected > 0 && received == expected

    fun add(page: MigrationPage) {
        var retained = false
        try {
            val first = pages.values.firstOrNull()
            if (first != null && (page.batchId != first.batchId || page.total != first.total)) throw ImportException(ImportError.INVALID_BATCH)
            val old = pages[page.index]
            if (old != null) {
                if (old === page) { retained = true; return }
                if (!MessageDigest.isEqual(old.fingerprint, page.fingerprint)) throw ImportException(ImportError.INVALID_BATCH)
                return
            }
            if (pages.values.sumOf { it.items.size } + page.items.size > 1000) throw ImportException(ImportError.TOO_LARGE)
            pages[page.index] = page
            retained = true
        } finally { if (!retained) page.close() }
    }

    fun takeComplete(): List<MigrationItem> {
        check(isComplete) { "Migration batch is incomplete" }
        val result = pages.values.flatMap { it.items }
        pages.values.forEach { it.fingerprint.fill(0) }
        pages.clear()
        return result
    }

    override fun close() { pages.values.forEach { it.close() }; pages.clear() }
}
