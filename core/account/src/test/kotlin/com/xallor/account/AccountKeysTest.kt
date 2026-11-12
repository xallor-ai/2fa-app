package com.xallor.account

import com.xallor.crypto.Envelope
import com.xallor.crypto.EnvelopeException
import com.xallor.protocol.*
import kotlinx.serialization.json.*
import java.util.Base64
import kotlin.test.*

class AccountKeysTest {
    private val fixture = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/account-key-v1.json")).readText()).jsonObject
    private val bundle = AccountKeyCodec.decode(fixture.getValue("bundle").toString().toByteArray())
    private val password get() = field("password").toCharArray()
    private fun field(name: String) = fixture.getValue(name).jsonPrimitive.content
    private fun hex(name: String) = field(name).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun snapshot() = Base64.getUrlDecoder().decode(field("snapshot"))
    private fun plaintext() = field("plaintext").toByteArray()
    private fun keys() = AccountKeys.derivePassword(bundle.scope, bundle.password, password)

    @Test fun `independent OpenSSL Argon2 HKDF AEAD fixture unlocks via both paths`() {
        val pass = password
        val result = AccountKdf.password(pass, bundle.password)
        assertContentEquals(hex("argon2"), result)
        result.fill(0)
        keys().use { keys ->
            keys.authenticationMaterial().use { auth -> auth.useBytes { assertContentEquals(hex("authentication"), it) } }
            keys.unlock(bundle).use { root ->
                assertContentEquals(plaintext(), root.openSnapshot(snapshot(), 7, 23))
                root.managementProof().use { proof -> proof.useBytes { assertContentEquals(hex("managementProof"), it) } }
            }
        }
        RecoveryKey.parse(field("recovery").toCharArray()).use { recovery ->
            recovery.unlock(bundle).use { root -> assertContentEquals(plaintext(), root.openSnapshot(snapshot(), 7, 23)) }
        }
        assertContentEquals(password, pass) // Caller retains ownership; production caller clears after use.
        pass.fill('\u0000')
    }

    @Test fun `enrollment generates independent random secrets and portable encrypted bundle`() {
        AccountKeys.enroll(bundle.scope, password).use { enrolled ->
            val serialized = AccountKeyCodec.encode(enrolled.bundle)
            val recoveredBundle = AccountKeyCodec.decode(serialized)
            val first = enrolled.vaultKey.sealSnapshot(plaintext(), 1, 1)
            val second = enrolled.vaultKey.sealSnapshot(plaintext(), 1, 1)
            assertFalse(first.contentEquals(second))
            assertFalse(first.toString(Charsets.ISO_8859_1).contains(field("plaintext")))
            val exported = enrolled.recoveryKey.export()
            assertEquals(48, exported.size)
            assertFalse(serialized.toString(Charsets.UTF_8).contains(String(exported)))
            RecoveryKey.parse(exported).use { recovery ->
                exported.fill('\u0000')
                recovery.unlock(recoveredBundle).use { root -> assertContentEquals(plaintext(), root.openSnapshot(first, 1, 1)) }
            }
            AccountKeys.derivePassword(bundle.scope, recoveredBundle.password, password).use { derived ->
                derived.authenticationMaterial().use { auth -> auth.useBytes { actual ->
                    enrolled.authentication.useBytes { assertContentEquals(it, actual) }
                } }
                derived.unlock(recoveredBundle).use { assertContentEquals(plaintext(), it.openSnapshot(second, 1, 1)) }
            }
            // Authentication is purpose-separated: handing the server this value does not directly unwrap the root.
            enrolled.authentication.useBytes { auth ->
                val context = "xallor:account:v1:password-wrap:${bundle.scope.accountId}:${bundle.scope.vaultId}:" +
                    "${recoveredBundle.password.profile}:${recoveredBundle.password.salt}"
                assertFailsWith<EnvelopeException> { Envelope.open(WireBytes.decode(recoveredBundle.passwordWrap, 90), auth, context) }
            }
            assertEquals("AccountEnrollment([REDACTED])", enrolled.toString())
            assertEquals("AccountVaultKey([REDACTED])", enrolled.vaultKey.toString())
            assertEquals("RecoveryKey([REDACTED])", enrolled.recoveryKey.toString())
        }
        AccountKeys.enroll(bundle.scope, password).use { a -> AccountKeys.enroll(bundle.scope, password).use { b ->
            assertNotEquals(a.bundle.password.salt, b.bundle.password.salt)
            assertNotEquals(a.bundle.recoveryId, b.bundle.recoveryId)
            assertFailsWith<EnvelopeException> { b.vaultKey.openSnapshot(a.vaultKey.sealSnapshot(byteArrayOf(42), 1, 1), 1, 1) }
        } }
    }

    @Test fun `wrong credentials tampering and context transplant cannot open root or snapshot`() {
        AccountKeys.derivePassword(bundle.scope, bundle.password, "an incorrect public password".toCharArray()).use {
            assertFailsWith<EnvelopeException> { it.unlock(bundle) }
        }
        RecoveryKey.generate().use { assertFailsWith<EnvelopeException> { it.unlock(bundle) } }
        keys().use { keys ->
            val wrapped = WireBytes.decode(bundle.passwordWrap, 90)
            for (index in wrapped.indices) {
                val changed = wrapped.copyOf().apply { this[index] = (this[index].toInt() xor 1).toByte() }
                assertFailsWith<EnvelopeException> { keys.unlock(bundle.copy(passwordWrap = WireBytes.encode(changed))) }
            }
            keys.unlock(bundle).use { root ->
                val encrypted = snapshot()
                encrypted.indices.forEach { index ->
                    val changed = encrypted.copyOf().apply { this[index] = (this[index].toInt() xor 1).toByte() }
                    assertFailsWith<EnvelopeException> { root.openSnapshot(changed, 7, 23) }
                }
                assertFailsWith<EnvelopeException> { root.openSnapshot(encrypted, 8, 23) }
                assertFailsWith<EnvelopeException> { root.openSnapshot(encrypted, 7, 24) }
                assertFailsWith<IllegalArgumentException> { root.openSnapshot(encrypted, 0, 1) }
                assertFailsWith<IllegalArgumentException> { root.sealSnapshot(byteArrayOf(), 1, -1) }
                val limit = root.sealSnapshot(byteArrayOf(), Long.MAX_VALUE, Long.MAX_VALUE)
                assertContentEquals(byteArrayOf(), root.openSnapshot(limit, Long.MAX_VALUE, Long.MAX_VALUE))
            }
            assertFailsWith<IllegalArgumentException> { keys.unlock(bundle.copy(password = PasswordParameters(WireBytes.encode(ByteArray(32))))) }
            assertEquals("PasswordKeys([REDACTED])", keys.toString())
        }
        RecoveryKey.parse(field("recovery").toCharArray()).use { recovery ->
            val wrapped = WireBytes.decode(bundle.recoveryWrap, 90)
            for (index in wrapped.indices) {
                val changed = wrapped.copyOf().apply { this[index] = (this[index].toInt() xor 1).toByte() }
                assertFailsWith<EnvelopeException> { recovery.unlock(bundle.copy(recoveryWrap = WireBytes.encode(changed))) }
            }
            val other = "44444444-4444-4444-8444-444444444444"
            assertFailsWith<EnvelopeException> { recovery.unlock(bundle.copy(recoveryId = other)) }
            assertFailsWith<EnvelopeException> { recovery.unlock(bundle.copy(scope = bundle.scope.copy(accountId = other))) }
            assertFailsWith<EnvelopeException> { recovery.unlock(bundle.copy(scope = bundle.scope.copy(vaultId = other))) }
            assertFailsWith<EnvelopeException> { recovery.unlock(bundle.copy(recoveryWrap = bundle.passwordWrap)) }
        }
    }

    @Test fun `password change preserves root and recovery but rotates salt and authentication`() {
        RecoveryKey.parse(field("recovery").toCharArray()).use { recovery -> recovery.unlock(bundle).use { root ->
            val newPassword = "a new long public password 2026".toCharArray()
            AccountKeys.changePassword(bundle, root, newPassword).use { change ->
                assertNotEquals(bundle.password.salt, change.bundle.password.salt)
                assertEquals(bundle.recoveryWrap, change.bundle.recoveryWrap)
                assertEquals(bundle.recoveryId, change.bundle.recoveryId)
                change.authentication.useBytes { assertFalse(it.contentEquals(hex("authentication"))) }
                AccountKeys.derivePassword(bundle.scope, change.bundle.password, newPassword).use { newKeys ->
                    newKeys.unlock(change.bundle).use { assertContentEquals(plaintext(), it.openSnapshot(snapshot(), 7, 23)) }
                    newKeys.authenticationMaterial().use { auth -> auth.useBytes { value ->
                        change.authentication.useBytes { assertContentEquals(it, value) }
                    } }
                }
                AccountKeys.derivePassword(bundle.scope, change.bundle.password, password).use { oldKeys ->
                    assertFailsWith<EnvelopeException> { oldKeys.unlock(change.bundle) }
                }
                recovery.unlock(change.bundle).use { assertContentEquals(plaintext(), it.openSnapshot(snapshot(), 7, 23)) }
                assertEquals("PasswordChange([REDACTED])", change.toString())
            }
            // Building a proposal does not mutate the old bundle; the server must CAS the replacement.
            keys().use { old -> old.unlock(bundle).use { assertContentEquals(plaintext(), it.openSnapshot(snapshot(), 7, 23)) } }
            assertFailsWith<IllegalArgumentException> { AccountKeys.changePassword(bundle.copy(scope = bundle.scope.copy(vaultId = bundle.scope.accountId)), root, newPassword) }
            newPassword.fill('\u0000')
        } }
    }

    @Test fun `closed owned handles reject later use and do not invalidate independent copies`() {
        val keys = keys()
        val auth = keys.authenticationMaterial()
        val root = keys.unlock(bundle)
        keys.close(); keys.close()
        assertFailsWith<IllegalStateException> { keys.unlock(bundle) }
        assertFailsWith<IllegalStateException> { keys.authenticationMaterial() }
        auth.useBytes { assertContentEquals(hex("authentication"), it) }
        auth.close()
        assertContentEquals(plaintext(), root.openSnapshot(snapshot(), 7, 23))
        root.close(); root.close()
        assertFailsWith<IllegalStateException> { root.managementProof() }
        val recovery = RecoveryKey.generate()
        recovery.close(); recovery.close()
        assertFailsWith<IllegalStateException> { recovery.export() }
        assertFailsWith<IllegalStateException> { recovery.unlock(bundle) }
        val enrollment = AccountKeys.enroll(bundle.scope, password)
        enrollment.close(); enrollment.close()
        assertFailsWith<IllegalStateException> { enrollment.authentication.useBytes { } }
        assertFailsWith<IllegalStateException> { enrollment.recoveryKey.export() }
        assertFailsWith<IllegalStateException> { enrollment.vaultKey.sealSnapshot(byteArrayOf(), 1, 1) }
    }

    @Test fun `invalid password recovery input and foreign identity fail without leaking inputs`() {
        for (invalid in listOf("short".toCharArray(), CharArray(1025) { 'x' }, "🔑🔑🔑🔑🔑🔑".toCharArray(), CharArray(12) { '\uD800' })) {
            val error = assertFailsWith<IllegalArgumentException> { AccountKeys.enroll(bundle.scope, invalid) }
            assertNull(error.cause)
            assertFalse(error.toString().contains(String(invalid)))
        }
        for (invalid in listOf("", "xrk1_abc", "other" + "A".repeat(43), "xrk1_" + "?".repeat(43), "xrk1_" + "A".repeat(42) + "B")) {
            val error = assertFailsWith<IllegalArgumentException> { RecoveryKey.parse(invalid.toCharArray()) }
            assertEquals("Invalid recovery key", error.message)
        }
        keys().use { original ->
            assertFailsWith<IllegalArgumentException> { original.unlock(bundle.copy(scope = bundle.scope.copy(accountId = bundle.scope.vaultId))) }
            original.unlock(bundle).use { root ->
                AccountKeys.derivePassword(bundle.scope.copy(accountId = bundle.scope.vaultId), bundle.password, password).use { foreign ->
                    assertFailsWith<IllegalArgumentException> { foreign.wrap(root) }
                    foreign.authenticationMaterial().use { auth -> auth.useBytes { assertFalse(it.contentEquals(hex("authentication"))) } }
                }
            }
        }
    }
}
