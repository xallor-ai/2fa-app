package com.xallor.crypto

import org.bouncycastle.crypto.generators.SCrypt
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class EnvelopeException : IllegalArgumentException("Invalid encrypted data or credentials")

/** Versioned authenticated binary format. Do not use password mode for server authentication. */
object Envelope {
    const val MAX_PLAINTEXT = 8 * 1024 * 1024
    private const val HEADER_SIZE = 4 + 1 + 1 + 4 + 16 + 12 + 4
    private const val SCRYPT_N = 32768
    private val random = SecureRandom()
    private val magic = byteArrayOf(0x58, 0x41, 0x4c, 0x45) // XALE

    fun randomKey(): ByteArray = ByteArray(32).also(random::nextBytes)

    fun seal(plaintext: ByteArray, key: ByteArray, context: String): ByteArray {
        require(key.size == 32) { "Invalid key size" }
        return sealInternal(plaintext, key, context, 0, 0, ByteArray(16))
    }

    fun open(envelope: ByteArray, key: ByteArray, context: String): ByteArray {
        require(key.size == 32) { "Invalid key size" }
        val header = parse(envelope, expectedMode = 0)
        return decrypt(envelope, header, key, context)
    }

    fun sealWithPassword(plaintext: ByteArray, password: CharArray, context: String): ByteArray {
        require(password.size in 12..1024) { "Password must contain 12 to 1024 characters" }
        val salt = ByteArray(16).also(random::nextBytes)
        val key = derive(password, salt, SCRYPT_N)
        return try { sealInternal(plaintext, key, context, 1, SCRYPT_N, salt) } finally { key.fill(0) }
    }

    fun openWithPassword(envelope: ByteArray, password: CharArray, context: String): ByteArray {
        if (password.size !in 1..1024) throw EnvelopeException()
        // Parse and limit parameters before any expensive KDF allocation.
        val header = parse(envelope, expectedMode = 1)
        val key = derive(password, header.salt, header.cost)
        return try { decrypt(envelope, header, key, context) } finally { key.fill(0) }
    }

    private fun derive(password: CharArray, salt: ByteArray, cost: Int): ByteArray {
        val encoded = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password))
        val bytes = ByteArray(encoded.remaining()).also(encoded::get)
        return try { SCrypt.generate(bytes, salt, cost, 8, 1, 32) }
        finally { bytes.fill(0); if (encoded.hasArray()) encoded.array().fill(0) }
    }

    private fun sealInternal(plaintext: ByteArray, key: ByteArray, context: String, mode: Int, cost: Int, salt: ByteArray): ByteArray {
        require(plaintext.size <= MAX_PLAINTEXT) { "Data exceeds limit" }
        val nonce = ByteArray(12).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_SIZE).put(magic).put(1).put(mode.toByte()).putInt(cost)
            .put(salt).put(nonce).putInt(plaintext.size + 16).array()
        val cipher = cipher(Cipher.ENCRYPT_MODE, key, nonce, header, context)
        return header + cipher.doFinal(plaintext)
    }

    private class Header(val salt: ByteArray, val nonce: ByteArray, val cost: Int)

    private fun parse(envelope: ByteArray, expectedMode: Int): Header {
        if (envelope.size !in (HEADER_SIZE + 16)..(HEADER_SIZE + MAX_PLAINTEXT + 16)) throw EnvelopeException()
        val input = ByteBuffer.wrap(envelope)
        val prefix = ByteArray(4).also(input::get)
        if (!prefix.contentEquals(magic) || input.get().toInt() != 1 || input.get().toInt() != expectedMode) throw EnvelopeException()
        val cost = input.int
        if ((expectedMode == 0 && cost != 0) || (expectedMode == 1 && cost != SCRYPT_N)) throw EnvelopeException()
        val salt = ByteArray(16).also(input::get)
        val nonce = ByteArray(12).also(input::get)
        if (expectedMode == 0 && salt.any { it != 0.toByte() }) throw EnvelopeException()
        val length = input.int
        if (length != envelope.size - HEADER_SIZE) throw EnvelopeException()
        return Header(salt, nonce, cost)
    }

    private fun decrypt(envelope: ByteArray, header: Header, key: ByteArray, context: String): ByteArray = try {
        val cipher = cipher(Cipher.DECRYPT_MODE, key, header.nonce, envelope.copyOfRange(0, HEADER_SIZE), context)
        cipher.doFinal(envelope, HEADER_SIZE, envelope.size - HEADER_SIZE)
    } catch (_: Exception) { throw EnvelopeException() }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, header: ByteArray, context: String): Cipher {
        require(context.length in 1..512) { "Invalid encryption context" }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
            updateAAD(context.toByteArray(Charsets.UTF_8))
        }
    }
}

