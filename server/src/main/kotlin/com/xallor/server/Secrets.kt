package com.xallor.server

import com.xallor.protocol.*
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.Closeable
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Semaphore
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class ApiError(val status: Int, val code: String) : RuntimeException(code)
internal fun invalid(): Nothing = throw ApiError(401, "invalid_credentials")
internal fun conflict(): Nothing = throw ApiError(409, "revision_conflict")

class ServerSecrets(master: ByteArray) : Closeable {
    private val key = master.copyOf().also { require(it.size == 32) { "Server secret must be 32 bytes" } }
    private val random = SecureRandom()
    fun randomBytes() = ByteArray(32).also(random::nextBytes)
    fun token(): String = WireBytes.encode(randomBytes())
    fun code(): String = random.nextInt(1_000_000).toString().padStart(6, '0')
    fun keyed(value: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256")); doFinal(value.toByteArray())
    }
    fun hashToken(token: String): ByteArray {
        val decoded = try { WireBytes.decode(token, 32) } catch (_: Exception) { invalid() }
        return try { sha256(decoded) } finally { decoded.fill(0) }
    }
    fun parameters(email: String): LoginParameters = LoginParameters(
        AccountScope(fakeId("account:$email"), fakeId("vault:$email")),
        PasswordParameters(WireBytes.encode(keyed("parameter-salt:$email"))))
    private fun fakeId(label: String): String {
        val bytes = keyed(label)
        bytes[6] = ((bytes[6].toInt() and 15) or 0x40).toByte()
        bytes[8] = ((bytes[8].toInt() and 63) or 0x80).toByte()
        return ByteBuffer.wrap(bytes).let { UUID(it.long, it.long).toString() }
    }
    fun fingerprint(): ByteArray = keyed("server-key-check-v1")
    override fun close() { key.fill(0) }
    override fun toString() = "ServerSecrets([REDACTED])"
    companion object { fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes) }
}

internal class AuthVerifier(val salt: ByteArray, val digest: ByteArray) {
    override fun toString() = "AuthVerifier([REDACTED])"
}

/** Bounded server work, in addition to the client's independent password KDF. */
internal class CredentialHasher(private val secrets: ServerSecrets) {
    private val permits = Semaphore(2)
    fun create(material: String): AuthVerifier {
        val salt = secrets.randomBytes()
        return AuthVerifier(salt, derive(material, salt))
    }
    fun verify(material: String, verifier: AuthVerifier): Boolean {
        val actual = derive(material, verifier.salt)
        return try { MessageDigest.isEqual(actual, verifier.digest) } finally { actual.fill(0) }
    }
    private fun derive(material: String, salt: ByteArray): ByteArray {
        val bytes = try { WireBytes.decode(material, 32) } catch (_: Exception) { invalid() }
        if (!permits.tryAcquire()) { bytes.fill(0); throw ApiError(503, "busy") }
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(19456)
            .withIterations(2).withParallelism(1).withSalt(salt).build()
        return try { ByteArray(32).also { Argon2BytesGenerator().apply { init(parameters); generateBytes(bytes, it) } } }
        finally { bytes.fill(0); parameters.clear(); permits.release() }
    }
}
