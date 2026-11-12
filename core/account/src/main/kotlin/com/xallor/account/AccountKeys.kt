package com.xallor.account

import com.xallor.crypto.Envelope
import com.xallor.crypto.EnvelopeException
import com.xallor.model.SecretBytes
import com.xallor.protocol.AccountKeyBundle
import com.xallor.protocol.AccountScope
import com.xallor.protocol.PasswordParameters
import com.xallor.protocol.WireBytes
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import java.io.Closeable
import java.nio.CharBuffer
import java.util.UUID

/** All purpose separation uses the standard BC HKDF implementation; never a hand-rolled KDF. */
internal object AccountKdf {
    fun expand(input: ByteArray, purpose: String): ByteArray = ByteArray(32).also { output ->
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(input, null, purpose.toByteArray(Charsets.UTF_8)))
            generateBytes(output, 0, output.size)
        }
    }

    // At most one 64 MiB account KDF per JVM. Call off the UI thread; no input-controlled cost.
    @Synchronized
    fun password(password: CharArray, parameters: PasswordParameters): ByteArray {
        require(password.size <= 1024 && Character.codePointCount(password, 0, password.size) >= 12) {
            "Password must contain 12 to 1024 characters"
        }
        val encoded = try { Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(password)) }
            catch (_: Exception) { throw IllegalArgumentException("Invalid password encoding") }
        val input = ByteArray(encoded.remaining()).also(encoded::get)
        val salt = WireBytes.decode(parameters.salt, 32)
        val config = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(65536).withIterations(3).withParallelism(1).withSalt(salt).build()
        val output = ByteArray(32)
        return try {
            Argon2BytesGenerator().apply { init(config); generateBytes(input, output) }
            output
        } catch (failure: Exception) { output.fill(0); throw failure }
        finally { input.fill(0); salt.fill(0); config.clear(); if (encoded.hasArray()) encoded.array().fill(0) }
    }
}

private fun AccountScope.context(purpose: String) = "xallor:account:v1:$purpose:$accountId:$vaultId"
private fun passwordContext(scope: AccountScope, parameters: PasswordParameters) =
    scope.context("password-wrap") + ":${parameters.profile}:${parameters.salt}"
private fun recoveryContext(bundle: AccountKeyBundle) = bundle.scope.context("recovery-wrap") + ":${bundle.recoveryId}"

/** A cloud root key is independent of the per-device local database key. */
class AccountVaultKey internal constructor(val scope: AccountScope, bytes: ByteArray) : Closeable {
    init { require(bytes.size == 32) { "Invalid key size" } }
    private val secret = SecretBytes(bytes)
    internal fun <T> useKey(block: (ByteArray) -> T): T = secret.useBytes(block)

    /** Send only over authenticated TLS for key-bundle changes; server stores a verifier, not this value. */
    fun managementProof(): SecretBytes = useKey { root ->
        val proof = AccountKdf.expand(root, scope.context("key-management"))
        try { SecretBytes(proof) } finally { proof.fill(0) }
    }

    fun sealSnapshot(plaintext: ByteArray, epoch: Long, revision: Long): ByteArray =
        snapshotKey(epoch, revision) { key, context -> Envelope.seal(plaintext, key, context) }

    fun openSnapshot(ciphertext: ByteArray, epoch: Long, revision: Long): ByteArray =
        snapshotKey(epoch, revision) { key, context -> Envelope.open(ciphertext, key, context) }

    private fun <T> snapshotKey(epoch: Long, revision: Long, block: (ByteArray, String) -> T): T {
        require(epoch > 0 && revision > 0) { "Invalid snapshot identity" }
        return useKey { root ->
            val context = scope.context("snapshot") + ":$epoch:$revision"
            val key = AccountKdf.expand(root, scope.context("snapshot-key") + ":$epoch")
            try { block(key, context) } finally { key.fill(0) }
        }
    }
    override fun close() = secret.close()
    override fun toString() = "AccountVaultKey([REDACTED])"
}

class RecoveryKey private constructor(bytes: ByteArray) : Closeable {
    private val secret = SecretBytes(bytes)
    internal fun <T> useKey(block: (ByteArray) -> T): T = secret.useBytes(block)
    fun export(): CharArray = useKey { (PREFIX + WireBytes.encode(it)).toCharArray() }

    fun unlock(bundle: AccountKeyBundle): AccountVaultKey = useKey { recovery ->
        val context = recoveryContext(bundle)
        val key = AccountKdf.expand(recovery, context)
        try { openRoot(bundle.scope, bundle.recoveryWrap, key, context) } finally { key.fill(0) }
    }
    override fun close() = secret.close()
    override fun toString() = "RecoveryKey([REDACTED])"

    companion object {
        private const val PREFIX = "xrk1_"
        fun generate(): RecoveryKey {
            val bytes = Envelope.randomKey()
            return try { RecoveryKey(bytes) } finally { bytes.fill(0) }
        }
        fun parse(text: CharArray): RecoveryKey {
            require(text.size == 48 && text.take(PREFIX.length).joinToString("") == PREFIX) { "Invalid recovery key" }
            val bytes = try { WireBytes.decode(String(text, PREFIX.length, text.size - PREFIX.length), 32) }
                catch (_: Exception) { throw IllegalArgumentException("Invalid recovery key") }
            return try { RecoveryKey(bytes) } finally { bytes.fill(0) }
        }
    }
}

class PasswordKeys internal constructor(
    val scope: AccountScope,
    val parameters: PasswordParameters,
    authentication: ByteArray,
    wrapping: ByteArray,
) : Closeable {
    private val authentication = SecretBytes(authentication)
    private val wrapping = SecretBytes(wrapping)
    fun authenticationMaterial(): SecretBytes = authentication.useBytes { SecretBytes(it) }

    fun unlock(bundle: AccountKeyBundle): AccountVaultKey {
        require(bundle.scope == scope && bundle.password == parameters) { "Account key context mismatch" }
        return wrapping.useBytes { openRoot(scope, bundle.passwordWrap, it, passwordContext(scope, parameters)) }
    }
    internal fun wrap(root: AccountVaultKey): String {
        require(root.scope == scope) { "Account key context mismatch" }
        return wrapping.useBytes { key -> root.useKey { WireBytes.encode(Envelope.seal(it, key, passwordContext(scope, parameters))) } }
    }
    override fun close() { authentication.close(); wrapping.close() }
    override fun toString() = "PasswordKeys([REDACTED])"
}

private fun openRoot(scope: AccountScope, wrapped: String, key: ByteArray, context: String): AccountVaultKey {
    val plaintext = Envelope.open(WireBytes.decode(wrapped, AccountKeyBundle.WRAPPED_KEY_SIZE), key, context)
    return try {
        if (plaintext.size != 32) throw EnvelopeException()
        AccountVaultKey(scope, plaintext)
    } finally { plaintext.fill(0) }
}

class AccountEnrollment internal constructor(
    val bundle: AccountKeyBundle,
    val vaultKey: AccountVaultKey,
    val recoveryKey: RecoveryKey,
    val authentication: SecretBytes,
) : Closeable {
    override fun close() { vaultKey.close(); recoveryKey.close(); authentication.close() }
    override fun toString() = "AccountEnrollment([REDACTED])"
}

class PasswordChange internal constructor(val bundle: AccountKeyBundle, val authentication: SecretBytes) : Closeable {
    override fun close() = authentication.close()
    override fun toString() = "PasswordChange([REDACTED])"
}

object AccountKeys {
    fun derivePassword(scope: AccountScope, parameters: PasswordParameters, password: CharArray): PasswordKeys {
        val root = AccountKdf.password(password, parameters)
        val auth = AccountKdf.expand(root, scope.context("password-auth"))
        val wrapping = AccountKdf.expand(root, scope.context("password-key"))
        return try { PasswordKeys(scope, parameters, auth, wrapping) }
        finally { root.fill(0); auth.fill(0); wrapping.fill(0) }
    }

    /** Caller owns the password and must clear it. Scope is confirmed by the registration protocol. */
    fun enroll(scope: AccountScope, password: CharArray): AccountEnrollment {
        val rawRoot = Envelope.randomKey()
        val root = try { AccountVaultKey(scope, rawRoot) } finally { rawRoot.fill(0) }
        val recovery = RecoveryKey.generate()
        try {
            return derivePassword(scope, newParameters(), password).use { keys ->
                val recoveryId = UUID.randomUUID().toString()
                val context = scope.context("recovery-wrap") + ":$recoveryId"
                val recoveryWrap = recovery.useKey { raw ->
                    val key = AccountKdf.expand(raw, context)
                    try { root.useKey { WireBytes.encode(Envelope.seal(it, key, context)) } } finally { key.fill(0) }
                }
                val bundle = AccountKeyBundle(scope, keys.parameters, recoveryId, keys.wrap(root), recoveryWrap)
                AccountEnrollment(bundle, root, recovery, keys.authenticationMaterial())
            }
        } catch (failure: Exception) { root.close(); recovery.close(); throw failure }
    }

    /** Produces a proposal. Server must commit bundle + auth verifier atomically with revision CAS and proof. */
    fun changePassword(bundle: AccountKeyBundle, root: AccountVaultKey, password: CharArray): PasswordChange {
        require(bundle.scope == root.scope) { "Account key context mismatch" }
        return derivePassword(root.scope, newParameters(), password).use { keys ->
            PasswordChange(bundle.copy(password = keys.parameters, passwordWrap = keys.wrap(root)), keys.authenticationMaterial())
        }
    }

    private fun newParameters(): PasswordParameters {
        val salt = Envelope.randomKey()
        return try { PasswordParameters(WireBytes.encode(salt)) } finally { salt.fill(0) }
    }
}
