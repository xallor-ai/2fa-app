package com.xallor.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.IDN
import java.util.Locale

object AuthJson { val json = Json { encodeDefaults = true; explicitNulls = false } }

object AccountInput {
    fun email(input: String): String {
        require(input.length in 3..320) { "Invalid email" }
        val trimmed = input.trim().lowercase(Locale.ROOT)
        val pieces = trimmed.split('@')
        require(pieces.size == 2) { "Invalid email" }
        val local = pieces[0]
        require(local.length in 1..64 && local.matches(Regex("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+")) &&
            !local.startsWith('.') && !local.endsWith('.') && !local.contains("..")) { "Invalid email" }
        val domain = try { IDN.toASCII(pieces[1], IDN.USE_STD3_ASCII_RULES) }
            catch (_: Exception) { throw IllegalArgumentException("Invalid email") }
        require(domain.contains('.') && domain.split('.').all { it.length in 1..63 } && !domain.endsWith('.')) { "Invalid email" }
        return "$local@$domain".also { require(it.length <= 254) { "Invalid email" } }
    }
    fun nickname(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 64 && it.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(it)) { "Invalid nickname" }
    }
}

@Serializable enum class EmailPurpose { REGISTER, LOGIN }
@Serializable data class EmailStart(val email: String, val purpose: EmailPurpose) {
    override fun toString() = "EmailStart([REDACTED])"
}
@Serializable data class ChallengeReply(val challengeId: String, val expiresAt: Long)
@Serializable data class EmailVerify(val challengeId: String, val code: String) {
    override fun toString() = "EmailVerify([REDACTED])"
}
@Serializable data class RegistrationAccess(val grant: String, val scope: AccountScope, val expiresAt: Long) {
    override fun toString() = "RegistrationAccess([REDACTED])"
}
@Serializable data class RegisterRequest(val grant: String, val nickname: String, val bundle: AccountKeyBundle,
    val authentication: String, val managementProof: String) {
    override fun toString() = "RegisterRequest([REDACTED])"
}
@Serializable data class ParametersRequest(val email: String) {
    override fun toString() = "ParametersRequest([REDACTED])"
}
@Serializable data class LoginParameters(val scope: AccountScope, val password: PasswordParameters)
@Serializable data class PasswordLogin(val email: String, val authentication: String) {
    override fun toString() = "PasswordLogin([REDACTED])"
}
@Serializable data class RefreshRequest(val refreshToken: String) {
    override fun toString() = "RefreshRequest([REDACTED])"
}
@Serializable data class AccountInfo(val scope: AccountScope, val email: String, val nickname: String, val keyRevision: Long) {
    override fun toString() = "AccountInfo([REDACTED])"
}
@Serializable data class SessionReply(val accessToken: String, val refreshToken: String, val expiresAt: Long,
    val refreshExpiresAt: Long, val account: AccountInfo) {
    override fun toString() = "SessionReply([REDACTED])"
}
@Serializable data class EmailVerified(val registration: RegistrationAccess? = null, val session: SessionReply? = null) {
    override fun toString() = "EmailVerified([REDACTED])"
}
@Serializable data class NicknameRequest(val nickname: String) {
    override fun toString() = "NicknameRequest([REDACTED])"
}
@Serializable data class KeyBundleReply(val revision: Long, val bundle: AccountKeyBundle) {
    override fun toString() = "KeyBundleReply([REDACTED])"
}
@Serializable data class PasswordChangeRequest(val expectedRevision: Long, val bundle: AccountKeyBundle,
    val authentication: String, val managementProof: String) {
    override fun toString() = "PasswordChangeRequest([REDACTED])"
}
@Serializable data class ApiFailure(val error: String)
@Serializable data class ApiSuccess(val ok: Boolean = true)
